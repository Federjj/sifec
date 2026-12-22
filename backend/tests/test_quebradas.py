"""
Aviso de corto plazo ante posible activación de quebradas de SENAMHI: el conector leído de muestras
reales de la GeoServer (21-12-2026: el sondeo, el nivel 3 comprimido como llega, el nivel 4 vacío y el
control con el aviso de lluvia de 24 h), la validación, las decisiones según la hora de Lima y la tarea
'quebradas' con la red y la BD simuladas; SQL_DIA en sqlite con la tabla de la migración; además el
texto de SQL_ZONAS, de la migración, de schema.sql y de celery_app. Sin red ni psycopg: solo librería
estándar (la descarga comprimida va contra un servidor local).
"""
import gzip
import http.server
import json
import logging
import re
import socketserver
import sqlite3
import threading
import unittest
import urllib.error
import urllib.parse
from contextlib import contextmanager
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
from unittest import mock

from backend import tareas
from backend.connectors import _http
from backend.connectors import senamhi_avisos
from backend.connectors import senamhi_quebradas as fuente
from backend.connectors.senamhi import HORA_PERU
from backend.ingesta import quebradas as tarea
from backend.ingesta.guardar import SQL_LATIDO

RAIZ = Path(__file__).resolve().parents[2]
MUESTRAS = Path(__file__).parent / "muestras"
SUPABASE = RAIZ / "supabase"   # no está en la imagen del worker

# Respuestas reales del 22-12-2026 a las 23:57 del 21 (hora de Lima), sin tocar: el aviso del 21-12-2026
# (número 355) tenía 673 polígonos, 618 de nivel 2, 55 de nivel 3 y ninguno de nivel 4.
SONDEO = (MUESTRAS / "senamhi_geoserver_quebradas_sondeo_20261221.json").read_bytes()
CONTROL = (MUESTRAS / "senamhi_geoserver_aviso24h_control_20261221.json").read_bytes()   # empieza por Nivel 2
NIVEL3_GZ = (MUESTRAS / "senamhi_geoserver_quebradas_nivel3_20261221.json.gz").read_bytes()   # el cuerpo tal cual
NIVEL3 = gzip.decompress(NIVEL3_GZ)                       # 55 polígonos de 22 distritos de Lima y Piura
NIVEL4 = (MUESTRAS / "senamhi_geoserver_quebradas_nivel4_20261221.json").read_bytes()   # vacío
VACIA = NIVEL4                                            # una consulta sin resultados, como la capa vacía
XML = (b'<?xml version="1.0" encoding="UTF-8"?><ServiceExceptionReport version="1.2.0"><ServiceException>'
       b'java.lang.RuntimeException: Unable to obtain connection</ServiceException></ServiceExceptionReport>')
FEATURES_3 = json.loads(NIVEL3)["features"]

D19, D20, D21, D22 = date(2026, 12, 19), date(2026, 12, 20), date(2026, 12, 21), date(2026, 12, 22)


def _lima(dia: int, hh: int, mm: int = 0) -> datetime:
    """Hora de Lima del `dia` de diciembre de 2026, en UTC (como la tarea recibe la hora)."""
    return datetime(2026, 12, dia, hh, mm, tzinfo=HORA_PERU).astimezone(timezone.utc)


AHORA = _lima(21, 14, 10)   # el aviso del 21 ya salió y rige


def _fc(features: list, total: int | None = None) -> bytes:
    return json.dumps({"type": "FeatureCollection", "totalFeatures": len(features) if total is None else total,
                       "features": features, "crs": None}).encode("utf-8")


def _features(nivel=3, cuantos=None, fecha="2026-12-21Z", **props) -> list:
    """Los polígonos reales del nivel 3 (los primeros `cuantos`) con otro nivel, fecha o propiedades."""
    return [{**f, "properties": {**f["properties"], "nivel": f"Nivel {nivel}", "fecha": fecha, **props}}
            for f in FEATURES_3[:cuantos]]


def _sondeo(total: int, fecha="2026-12-21Z", nivel="Nivel 2") -> bytes:
    """La respuesta real del sondeo con otro total, fecha o nivel."""
    fc = json.loads(SONDEO)
    fc["totalFeatures"] = total
    fc["features"][0]["properties"].update(nivel=nivel, fecha=fecha)
    return json.dumps(fc).encode("utf-8")


def _del_22(datos: bytes) -> bytes:
    return datos.replace(b'"2026-12-21Z"', b'"2026-12-22Z"')


# Un aviso de 65 polígonos: 10 de nivel 2 (polígonos reales del nivel 3 con otro nivel), el nivel 3 real
# y el nivel 4 vacío real.
NIVEL2_10 = _fc(_features(nivel=2, cuantos=10))
NIVELES_65 = {2: NIVEL2_10, 3: NIVEL3, 4: NIVEL4}
SONDEO_65 = _sondeo(65)


def _guardado(estado="con_zonas", poligonos=673, distritos=124, nivel_max=3, km2=14265.5,
              descartados=0) -> tarea.Guardado:
    if estado == "sin_zonas":
        return tarea.Guardado("sin_zonas", 0, 0, None, 0.0)
    return tarea.Guardado(estado, poligonos, distritos, nivel_max, km2, descartados)


# ---------------------------------------------------------------------------------------
# Conector: muestras reales y validación
# ---------------------------------------------------------------------------------------
class TestMuestrasReales(unittest.TestCase):
    def test_sondeo(self):
        self.assertEqual(fuente.parse_sondeo(SONDEO), fuente.Sondeo(673, D21))

    def test_control_no_necesita_el_nivel_1(self):
        # el primer elemento del aviso de 24 h fue de nivel 2: el control solo lee la fecha
        self.assertEqual(json.loads(CONTROL)["features"][0]["properties"]["nivel"], "Nivel 2")
        self.assertEqual(fuente.parse_control(CONTROL), D21)

    def test_nivel_3_comprimido(self):
        # el cuerpo comprimido tal cual llegó (chunked, sin Content-Length) pasa por el mismo camino que _http
        self.assertEqual(_http._descomprimir(NIVEL3_GZ, fuente.MAX_NIVEL_BYTES), NIVEL3)
        nivel = fuente.parse_nivel(NIVEL3, 3, D21)
        self.assertEqual((nivel.nivel, nivel.total, len(nivel.poligonos), nivel.descartados, nivel.sin_nombre),
                         (3, 55, 55, {}, 0))
        primero = nivel.poligonos[0]
        self.assertEqual(primero[:4], (3, "Lima", "Huaral", "Ihuari"))
        # la geometría queda igual, en JSON compacto
        self.assertNotIn(" ", primero.geometria)
        self.assertEqual(json.loads(primero.geometria), FEATURES_3[0]["geometry"])
        distritos = {p[1:4] for p in nivel.poligonos}
        self.assertEqual(len(distritos), 22)
        self.assertEqual({d for d, _, _ in distritos}, {"Lima", "Piura"})
        self.assertIn(("Lima", "Huarochiri", "San Andres de Tupicocha"), distritos)
        self.assertIn(("Lima", "Huarochiri", "Santo Domingo de los Olleros"), distritos)
        self.assertIn(("Piura", "Sullana", "Lancones"), distritos)

    def test_nivel_4_vacio(self):
        self.assertEqual(fuente.parse_nivel(NIVEL4, 4, D21), fuente.Nivel(4, 0, [], {}, 0))

    def test_capa_vacia_en_el_sondeo(self):
        self.assertEqual(fuente.parse_sondeo(VACIA), fuente.Sondeo(0, None))

    def test_las_muestras_no_traen_textos_ni_nombres_de_personas(self):
        for datos in (SONDEO, CONTROL, NIVEL3, NIVEL4):
            texto = datos.decode("utf-8")
            self.assertNotIn("respons", texto)
            self.assertNotIn("descripcion", texto)


class TestValidacion(unittest.TestCase):
    def test_error_de_la_geoserver_con_http_200(self):
        for parse in (fuente.parse_sondeo, fuente.parse_control, lambda d: fuente.parse_nivel(d, 3, D21)):
            with self.assertRaisesRegex(ValueError, "no es JSON"):
                parse(XML)
        with self.assertRaisesRegex(ValueError, "no es JSON"):
            fuente.parse_sondeo(b"\xff\xfe")

    def test_otra_forma(self):
        casos = {
            "lista": b"[]",
            "sin features": b'{"type":"FeatureCollection","totalFeatures":0}',
            "otro tipo": b'{"type":"Feature","totalFeatures":0,"features":[]}',
            "total texto": b'{"type":"FeatureCollection","totalFeatures":"1","features":[]}',
            "total negativo": b'{"type":"FeatureCollection","totalFeatures":-1,"features":[]}',
            "total booleano": b'{"type":"FeatureCollection","totalFeatures":true,"features":[]}',
            "sin total": b'{"type":"FeatureCollection","features":[]}',
        }
        for nombre, datos in casos.items():
            with self.subTest(nombre), self.assertRaises(ValueError):
                fuente.parse_sondeo(datos)

    def test_sondeo_que_no_cuadra(self):
        with self.assertRaisesRegex(ValueError, "sin ningún elemento"):
            fuente.parse_sondeo(_fc([], total=5))
        with self.assertRaisesRegex(ValueError, "totalFeatures 0 con 1"):
            fuente.parse_sondeo(_fc(_features(cuantos=1), total=0))
        for nivel in ("Nivel 1", "Nivel 5", "nivel 2", None):
            with self.subTest(nivel), self.assertRaisesRegex(ValueError, "nivel desconocido"):
                fuente.parse_sondeo(_sondeo(10, nivel=nivel))
        with self.assertRaisesRegex(ValueError, "fecha que no se entiende"):
            fuente.parse_sondeo(_sondeo(10, fecha="21/12/2026"))

    def test_control_vacio_no_es_calma(self):
        with self.assertRaisesRegex(ValueError, "vino vacía"):
            fuente.parse_control(VACIA)

    def test_nivel_recortado(self):
        with self.assertRaisesRegex(ValueError, "trajo 50 de 55 polígonos"):
            fuente.parse_nivel(_fc(FEATURES_3[:50], total=55), 3, D21)

    def test_nivel_con_poligonos_de_otro_nivel(self):
        datos = _fc(FEATURES_3[:3] + _features(nivel=2, cuantos=1))
        with self.assertRaisesRegex(ValueError, "el filtro no funcionó"):
            fuente.parse_nivel(datos, 3, D21)
        with self.assertRaisesRegex(ValueError, "el filtro no funcionó"):
            fuente.parse_nivel(_fc(_features(nivel=1, cuantos=2)), 3, D21)

    def test_nivel_de_otra_fecha_es_capa_en_cambio(self):
        datos = _fc(FEATURES_3[:3] + _features(cuantos=1, fecha="2026-12-22Z"))
        with self.assertRaises(fuente.CapaEnCambio) as error:
            fuente.parse_nivel(datos, 3, D21)
        self.assertIsInstance(error.exception, ValueError)
        self.assertIn("22-12-2026", str(error.exception))

    def test_geometrias_que_no_se_pueden_usar(self):
        malas = _features(cuantos=7)
        malas[0]["geometry"] = None
        malas[1]["geometry"] = {"type": "Point", "coordinates": [-77.0, -12.0]}
        malas[2]["geometry"] = {"type": "MultiPolygon", "coordinates": [[[["-77", -12], [-77, -12.1],
                                                                          [-77.1, -12.1], ["-77", -12]]]]}
        malas[3]["geometry"] = {"type": "MultiPolygon", "coordinates": [[[[-77, -12], [-77, -12.1], [-77, -12]]]]}
        malas[4]["geometry"] = {"type": "MultiPolygon", "coordinates": []}
        # lon y lat cruzadas
        malas[5]["geometry"] = {"type": "MultiPolygon",
                                "coordinates": [[[[y, x] for x, y in anillo] for anillo in pol]
                                                for pol in FEATURES_3[5]["geometry"]["coordinates"]]}
        malas[6]["geometry"] = {"type": "MultiPolygon", "coordinates": [[[[float("nan"), -12], [-77, -12.1],
                                                                          [-77.1, -12.1], [-77, -12]]]]}
        poligono = {"type": "Polygon", "coordinates": FEATURES_3[7]["geometry"]["coordinates"][0]}
        buena = {**FEATURES_3[7], "geometry": poligono}
        nivel = fuente.parse_nivel(_fc(malas + [buena]), 3, D21)
        self.assertEqual(nivel.descartados, {"sin polígono": 2, "coordenadas mal formadas": 4, "fuera del Perú": 1})
        self.assertEqual(nivel.total, 8)
        [usado] = nivel.poligonos   # un Polygon también sirve
        self.assertEqual(json.loads(usado.geometria), poligono)

    def test_sin_nombre_se_guarda_igual(self):
        features = _features(cuantos=3)
        features[0]["properties"]["nombdist"] = "  "
        features[1]["properties"].pop("nombdep")
        nivel = fuente.parse_nivel(_fc(features), 3, D21)
        self.assertEqual(nivel.sin_nombre, 2)
        self.assertEqual([p[1:4] for p in nivel.poligonos],
                         [("Lima", "Huaral", ""), ("", "Huaura", "Ambar"), ("Lima", "Huaura", "Leoncio Prado")])


class TestTextos(unittest.TestCase):
    def test_nombre_lugar(self):
        casos = {
            "SAN ANDRES DE TUPICOCHA": "San Andres de Tupicocha",
            "JOSE CRESPO Y CASTILLO": "Jose Crespo y Castillo",
            "SANTO DOMINGO DE LOS OLLEROS": "Santo Domingo de los Olleros",
            "  LA   LIBERTAD ": "La Libertad",          # la primera palabra va con mayúscula
            "DE LA CRUZ": "De la Cruz",
            "SANTA CRUZ DE TOLED": "Santa Cruz de Toled",  # cortado por SENAMHI: queda así
            "HUAMALIES": "Huamalies",                       # sin tildes inventadas
            "ÁNCASH": "Áncash",
            "": None, "   ": None, None: None, 12: None,
        }
        for crudo, esperado in casos.items():
            with self.subTest(crudo):
                self.assertEqual(fuente.nombre_lugar(crudo), esperado)

    def test_nivel_de(self):
        self.assertEqual([fuente.nivel_de(f"Nivel {n}") for n in (2, 3, 4)], [2, 3, 4])
        for valor in ("Nivel 1", "Nivel 5", "nivel 2", " Nivel 2", "Nivel 2 ", "2", 2, None):
            with self.subTest(valor):
                self.assertIsNone(fuente.nivel_de(valor))
        self.assertEqual(fuente.NIVEL_COLOR, {2: "amarillo", 3: "naranja", 4: "rojo"})

    def test_vigencia(self):
        # de las 13:00 de Lima de su fecha a las 13:00 del día siguiente
        inicio, fin = fuente.vigencia(D21)
        self.assertEqual(inicio, datetime(2026, 12, 21, 18, 0, tzinfo=timezone.utc))
        self.assertEqual(fin, datetime(2026, 12, 22, 18, 0, tzinfo=timezone.utc))

    def test_urls(self):
        def consulta(url):
            base, _, q = url.partition("?")
            return base, {k: v for k, [v] in urllib.parse.parse_qs(q).items()}

        comunes = {"service": "WFS", "version": "1.0.0", "request": "GetFeature", "outputFormat": "application/json"}
        base, q = consulta(fuente.url_sondeo())
        self.assertEqual(base, "https://idesep.senamhi.gob.pe/geoserver/g_acti_quebrada/ows")
        self.assertEqual(q, {**comunes, "typeName": "g_acti_quebrada:view_av_activ_qdra",
                             "propertyName": "nivel,fecha", "maxFeatures": "1"})
        base, q = consulta(fuente.url_nivel(3))
        self.assertEqual(base, fuente.WFS_QUEBRADAS)
        self.assertEqual(q, {**comunes, "typeName": fuente.CAPA, "cql_filter": "nivel='Nivel 3'",
                             "propertyName": "nivel,fecha,nombdep,nombprov,nombdist,geom"})
        # ni el texto de SENAMHI (el del nivel 3 está mal) ni el nombre de quien elaboró el aviso
        self.assertNotIn("descripcion", fuente.url_nivel(3))
        self.assertNotIn("respons", fuente.url_nivel(3))
        base, q = consulta(fuente.url_control())
        self.assertEqual(base, "https://idesep.senamhi.gob.pe/geoserver/g_prono_pp_24h/ows")
        self.assertEqual(q, {**comunes, "typeName": "g_prono_pp_24h:view_aviso24h", "propertyName": "nivel,fecha",
                             "maxFeatures": "1"})


# ---------------------------------------------------------------------------------------
# Descargas contra un servidor local que responde como la GeoServer
# ---------------------------------------------------------------------------------------
class _GeoServer(http.server.BaseHTTPRequestHandler):
    """El nivel 3 comprimido y chunked (sin Content-Length) como lo manda IDESEP; el sondeo y el control, planos."""

    protocol_version = "HTTP/1.1"
    pedidos: list = []   # (ruta, consulta, Accept-Encoding)

    def do_GET(self):
        ruta, _, q = self.path.partition("?")
        consulta = {k: v for k, [v] in urllib.parse.parse_qs(q).items()}
        type(self).pedidos.append((ruta, consulta, self.headers.get("Accept-Encoding")))
        if ruta == "/geoserver/g_prono_pp_24h/ows":
            return self._enviar(CONTROL)
        if consulta.get("maxFeatures") == "1":
            return self._enviar(SONDEO)
        if consulta.get("cql_filter") == "nivel='Nivel 3'" and "gzip" in (self.headers.get("Accept-Encoding") or ""):
            return self._enviar(NIVEL3_GZ, comprimido=True)
        return self._enviar(XML)

    def _enviar(self, cuerpo, comprimido=False):
        self.send_response(200)
        self.send_header("Content-Type", "application/json;charset=UTF-8")
        if comprimido:
            self.send_header("Content-Encoding", "gzip")
        self.send_header("Transfer-Encoding", "chunked")
        self.send_header("Connection", "close")
        self.end_headers()
        for i in range(0, len(cuerpo), 4096):
            trozo = cuerpo[i:i + 4096]
            self.wfile.write(b"%x\r\n%s\r\n" % (len(trozo), trozo))
        self.wfile.write(b"0\r\n\r\n")
        self.close_connection = True

    def log_message(self, *args):
        pass


class TestDescargas(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.srv = socketserver.TCPServer(("127.0.0.1", 0), _GeoServer)
        cls.base = f"http://127.0.0.1:{cls.srv.server_address[1]}/geoserver"
        threading.Thread(target=cls.srv.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.srv.shutdown()
        cls.srv.server_close()

    def setUp(self):
        _GeoServer.pedidos.clear()
        for nombre, valor in (("WFS_QUEBRADAS", f"{self.base}/g_acti_quebrada/ows"),
                              ("WFS_24H", f"{self.base}/g_prono_pp_24h/ows")):
            parche = mock.patch.object(fuente, nombre, valor)
            parche.start()
            self.addCleanup(parche.stop)

    def test_nivel_comprimido_y_chunked(self):
        nivel = fuente.leer_nivel(3, D21)
        self.assertEqual((nivel.total, len(nivel.poligonos)), (55, 55))
        [(ruta, consulta, codificacion)] = _GeoServer.pedidos
        self.assertEqual((ruta, codificacion), ("/geoserver/g_acti_quebrada/ows", "gzip"))
        self.assertEqual(consulta["propertyName"], fuente.CAMPOS)

    def test_sondeo_y_control_sin_comprimir(self):
        self.assertEqual(fuente.sondeo(), fuente.Sondeo(673, D21))
        self.assertEqual(fuente.control(), D21)
        self.assertEqual([c for _, _, c in _GeoServer.pedidos], ["identity", "identity"])

    def test_error_xml_no_se_reintenta(self):
        with self.assertRaisesRegex(ValueError, "no es JSON"):
            fuente.leer_nivel(2, D21)
        self.assertEqual(len(_GeoServer.pedidos), 1)


# ---------------------------------------------------------------------------------------
# Decisiones según la hora de Lima
# ---------------------------------------------------------------------------------------
class TestDecisiones(unittest.TestCase):
    def test_rige_y_renovando(self):
        self.assertEqual(tarea.rige(_lima(22, 12, 59)), D21)
        self.assertEqual(tarea.rige(_lima(22, 13, 0)), D22)
        self.assertEqual(tarea.rige(_lima(21, 23, 30)), D21)   # 04:30 del 22 en UTC
        self.assertEqual([tarea.renovando(_lima(21, h, m)) for h, m in ((10, 59), (11, 0), (14, 59), (15, 0))],
                         [False, True, True, False])

    def test_capa_con_poligonos(self):
        mismo = {D21: _guardado(poligonos=673)}
        casos = [
            # (nombre, sondeo, guardados, ahora) -> (acción, fecha, falla)
            ("nuevo", fuente.Sondeo(673, D21), {}, _lima(21, 12, 30), ("bajar", D21, None)),
            ("igual al guardado", fuente.Sondeo(673, D21), mismo, _lima(21, 15), ("confirmar", D21, None)),
            ("otro total", fuente.Sondeo(680, D21), mismo, _lima(21, 15), ("bajar", D21, None)),
            ("guardado sin zonas", fuente.Sondeo(5, D21), {D21: _guardado("sin_zonas")}, _lima(21, 15),
             ("bajar", D21, None)),
            ("el de ayer, que rige", fuente.Sondeo(673, D21), mismo, _lima(22, 12, 59), ("confirmar", D21, None)),
            ("el de ayer, vencido", fuente.Sondeo(673, D21), mismo, _lima(22, 13), ("nada", D21, None)),
            ("vencido desde las 15", fuente.Sondeo(673, D21), mismo, _lima(22, 15), ("nada", D21, "atrasado")),
            ("de antes de ayer", fuente.Sondeo(673, D20), {}, _lima(22, 9), ("nada", D20, "atrasado")),
            ("de mañana", fuente.Sondeo(10, D22), {}, _lima(21, 23, 30), ("nada", None, "sondeo")),
            ("de hoy a medianoche", fuente.Sondeo(10, D22), {}, _lima(22, 0, 10), ("bajar", D22, None)),
        ]
        for nombre, sondeo, guardados, ahora, esperado in casos:
            with self.subTest(nombre):
                d = tarea.decidir_capa(sondeo, guardados, ahora)
                self.assertEqual((d.accion, d.fecha, d.falla), esperado)
                self.assertEqual(d.aviso is not None, d.accion == "nada")

    def test_capa_vacia(self):
        con_zonas, sin_zonas = _guardado(), _guardado("sin_zonas")
        casos = [
            # (nombre, control, guardados, ahora) -> (acción, fecha, falla)
            # el de 24 h sale antes que el de quebradas: hasta las 15:00 la capa vacía puede ser la de ayer
            ("24 h de hoy, a las 9", D21, {}, _lima(21, 9), ("nada", D21, None)),
            ("24 h de hoy, renovando", D21, {}, _lima(21, 12), ("nada", D21, None)),
            ("24 h de hoy, a las 14:59", D21, {}, _lima(21, 14, 59), ("nada", D21, None)),
            ("aviso de hoy sin zonas", D21, {}, _lima(21, 15), ("sin_zonas", D21, None)),
            ("ya guardado sin zonas", D21, {D21: sin_zonas}, _lima(21, 16), ("confirmar", D21, None)),
            ("hoy con zonas guardadas, renovando", D21, {D21: con_zonas}, _lima(21, 14), ("nada", D21, None)),
            ("hoy con zonas guardadas", D21, {D21: con_zonas}, _lima(21, 16), ("nada", D21, "vacia")),
            ("ayer sin zonas, rige", D20, {D20: sin_zonas}, _lima(21, 10), ("confirmar", D20, None)),
            ("ayer con zonas, rige", D20, {D20: con_zonas}, _lima(21, 10), ("nada", D20, "vacia")),
            ("ayer con zonas, renovando", D20, {D20: con_zonas}, _lima(21, 12), ("nada", D20, None)),
            ("ayer sin leer, rige", D20, {}, _lima(21, 10), ("nada", D20, "vacia")),
            ("ayer vencido, renovando", D20, {D20: sin_zonas}, _lima(21, 13, 30), ("nada", None, None)),
            ("ayer vencido desde las 15", D20, {D20: sin_zonas}, _lima(21, 15), ("nada", None, "atrasado")),
            ("de antes de ayer", D19, {}, _lima(21, 9), ("nada", None, "atrasado")),
            ("de mañana", D22, {}, _lima(21, 23), ("nada", None, "control")),
        ]
        for nombre, control, guardados, ahora, esperado in casos:
            with self.subTest(nombre):
                d = tarea.decidir_vacia(control, guardados, ahora)
                self.assertEqual((d.accion, d.fecha, d.falla), esperado)
                self.assertEqual(d.aviso is not None, d.accion == "nada")
                # una capa vacía nunca borra un aviso guardado con zonas
                if guardados.get(control) == con_zonas:
                    self.assertEqual(d.accion, "nada")
                # ni da calma antes de las 15:00
                if d.accion == "sin_zonas":
                    self.assertGreaterEqual(ahora.astimezone(HORA_PERU).time(), tarea.ATRASADO_DESDE)

    def test_recortar_avisos(self):
        self.assertEqual(tarea._recortar(["a"] * 3), ["a"] * 3)
        self.assertEqual(tarea._recortar([str(i) for i in range(25)]), [str(i) for i in range(20)] + ["... y 5 más"])


# ---------------------------------------------------------------------------------------
# Tarea con la red y la BD simuladas
# ---------------------------------------------------------------------------------------
class _Red:
    """
    Responde como la GeoServer por URL y anota cada pedido (qué, max_bytes, comprimido). sondeos: una
    respuesta por sondeo, en orden (la última se repite); niveles: {n: bytes o excepción}.
    """

    def __init__(self, sondeos=(SONDEO_65,), control=CONTROL, niveles=None):
        self.sondeos = list(sondeos)
        self.control = control
        self.niveles = dict(NIVELES_65 if niveles is None else niveles)
        self.pedidos: list[tuple[str, int, bool]] = []

    def plano(self, url, max_bytes=None):
        return self._responder(url, max_bytes, False)

    def gzip(self, url, max_bytes):
        return self._responder(url, max_bytes, True)

    def _responder(self, url, max_bytes, comprimido):
        if url == fuente.url_sondeo():
            que, respuesta = "sondeo", self.sondeos.pop(0) if len(self.sondeos) > 1 else self.sondeos[0]
        elif url == fuente.url_control():
            que, respuesta = "control", self.control
        else:
            n = next((n for n in fuente.NIVELES if url == fuente.url_nivel(n)), None)
            if n is None:
                raise AssertionError(f"URL inesperada: {url}")
            que, respuesta = f"nivel {n}", self.niveles[n]
        self.pedidos.append((que, max_bytes, comprimido))
        if isinstance(respuesta, BaseException):
            raise respuesta
        return respuesta

    def que(self) -> list[str]:
        return [q for q, _, _ in self.pedidos]


def _caida():
    return urllib.error.URLError(TimeoutError("timed out"))


@contextmanager
def _red_simulada(red):
    with mock.patch.object(_http, "get_bytes", red.plano), mock.patch.object(_http, "get_bytes_gzip", red.gzip), \
         mock.patch.object(_http.time, "sleep") as espera, mock.patch.dict(_http._caidos, clear=True), \
         mock.patch.dict(_http._fallas, clear=True):
        yield espera


INICIO = "-- conectar()"   # marca de cada conexión abierta en el registro

CLAVES_RESUMEN = {"via", "fecha", "estado", "poligonos", "nivel_max", "distritos", "km2", "rige", "rige_estado",
                  "descargado", "descartados", "sin_nombre", "purgados", "atribucion", "fallas", "avisos"}


class _Cursor:
    def __init__(self, conn):
        self.conn, self.ultima = conn, None

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False

    def execute(self, sql, params=None):
        self.conn.registro.append((sql, params))
        self.ultima = sql

    def fetchone(self):
        if self.ultima == tarea.SQL_HAY_TABLAS:
            return (self.conn.migrada,)
        if self.ultima == tarea.SQL_DIA:
            return self.conn.totales
        assert self.ultima == tarea.SQL_PURGA, self.ultima
        return (self.conn.purgados,)

    def fetchall(self):
        assert self.ultima == tarea.SQL_GUARDADOS, self.ultima
        return [(fecha, *g) for fecha, g in self.conn.guardados.items()]


class _Conexion:
    """Anota cada sentencia. guardados: {fecha: Guardado} de aviso_quebrada_dia; totales: lo que da SQL_DIA."""

    def __init__(self, migrada=True, guardados=None, totales=(22, 3, 1520.3), purgados=0):
        self.migrada, self.guardados, self.totales, self.purgados = migrada, guardados or {}, totales, purgados
        self.registro: list = []

    def cursor(self):
        return _Cursor(self)

    def params(self, sql):
        return [p for s, p in self.registro if s == sql]

    def sentencias(self):
        return [s for s, _ in self.registro]

    def escritura(self) -> list[str]:
        """Las sentencias de la conexión que tomó el candado (una sola)."""
        bloques, actual = [], None
        for s in self.sentencias():
            if s == INICIO:
                actual = []
                bloques.append(actual)
            else:
                actual.append(s)
        [bloque] = [b for b in bloques if tarea.SQL_CANDADO in b]
        return bloque


class _Reloj:
    def __init__(self, paso=0.0):
        self.t, self.paso = 0.0, paso

    def __call__(self):
        actual = self.t
        self.t += self.paso
        return actual


class _ConTarea(unittest.TestCase):
    def setUp(self):
        logging.disable(logging.ERROR)   # la tarea avisa de las fallas simuladas
        self.addCleanup(logging.disable, logging.NOTSET)

    def correr(self, red=None, conn=None, ahora=AHORA, reloj=None):
        red = red or _Red()
        conn = conn or _Conexion()

        @contextmanager
        def falso_conectar():
            conn.registro.append((INICIO, None))
            yield conn

        self.excepcion = None
        with mock.patch.object(tarea, "conectar", falso_conectar), _red_simulada(red) as espera, \
             mock.patch.object(tarea, "_reloj", reloj or _Reloj()):
            try:
                devuelto = tarea.actualizar(ahora)
            except Exception as e:
                self.excepcion, devuelto = e, None
        self.esperas = [c.args[0] for c in espera.call_args_list]
        [(servicio, datos)] = conn.params(SQL_LATIDO)   # el latido se escribe siempre, una vez
        self.assertEqual(servicio, "quebradas")
        resumen = json.loads(datos)
        self.assertEqual(set(resumen), CLAVES_RESUMEN)
        self.assertEqual(resumen["atribucion"], senamhi_avisos.ATRIBUCION)
        self.assertEqual(conn.registro[:2], [(INICIO, None), (tarea.SQL_HAY_TABLAS, None)])
        # con fallas, excepción después del latido; sin fallas, devuelve el resumen
        if resumen["fallas"]:
            self.assertIsInstance(self.excepcion, RuntimeError)
            for falla in resumen["fallas"] if conn.migrada else ():
                self.assertIn(falla, str(self.excepcion))
        else:
            self.assertIsNone(self.excepcion)
            self.assertEqual(devuelto, resumen)
        if conn.migrada:
            self.assertEqual(conn.params(tarea.SQL_GUARDADOS), [(ahora.astimezone(HORA_PERU).date() - timedelta(1),)])
            escritura = conn.escritura()
            self.assertEqual((escritura[0], escritura[-1]), (tarea.SQL_CANDADO, SQL_LATIDO))
            self.assertEqual(conn.params(tarea.SQL_PURGA),
                             [{"limite": ahora.astimezone(HORA_PERU).date() - timedelta(days=60)}])
        return conn, red, resumen

    def zonas(self, conn) -> dict[int, list[dict]]:
        """Las filas de cada SQL_ZONAS por nivel, comprobando sus parámetros fijos."""
        salida = {}
        for p in conn.params(tarea.SQL_ZONAS):
            self.assertEqual({k: v for k, v in p.items() if k != "poligonos"},
                             {"fecha": p["fecha"], "min_m2": 10_000, "tolerancia": 0.001, "tolerancia_mapa": 0.002})
            filas = json.loads(p["poligonos"])
            [nivel] = {f["n"] for f in filas}
            salida[nivel] = filas
        return salida


class TestTarea(_ConTarea):
    def test_sin_la_migracion_no_consulta_nada(self):
        conn, red, resumen = self.correr(conn=_Conexion(migrada=False))
        self.assertIn("aplicar la migración 20261222000000_aviso_quebrada", str(self.excepcion))
        self.assertEqual(red.pedidos, [])
        self.assertEqual(conn.sentencias(), [INICIO, tarea.SQL_HAY_TABLAS, INICIO, SQL_LATIDO])
        self.assertEqual((resumen["fallas"], resumen["avisos"]), (["migracion"], [tarea.AVISO_SIN_TABLAS]))
        self.assertIsNone(resumen["via"])

    def test_aviso_nuevo_se_baja_y_se_guarda(self):
        conn, red, resumen = self.correr(conn=_Conexion(guardados={D20: _guardado()}))
        self.assertEqual(red.que(), ["sondeo", "nivel 2", "nivel 3", "nivel 4", "sondeo"])
        livianos = {(m, c) for q, m, c in red.pedidos if q == "sondeo"}
        niveles = {(m, c) for q, m, c in red.pedidos if q.startswith("nivel")}
        self.assertEqual((livianos, niveles), ({(senamhi_avisos.MAX_LIVIANO_BYTES, False)},
                                               {(fuente.MAX_NIVEL_BYTES, True)}))
        # el nivel 4 vino vacío: no se arma nada para él
        self.assertEqual(conn.escritura(), [tarea.SQL_CANDADO, tarea.SQL_BORRAR, tarea.SQL_ZONAS, tarea.SQL_ZONAS,
                                            tarea.SQL_DIA, tarea.SQL_CONFIRMAR, tarea.SQL_PURGA, SQL_LATIDO])
        self.assertEqual(conn.params(tarea.SQL_BORRAR), [{"fecha": D21}])
        zonas = self.zonas(conn)
        self.assertEqual({n: len(f) for n, f in zonas.items()}, {2: 10, 3: 55})
        self.assertEqual({p["fecha"] for p in conn.params(tarea.SQL_ZONAS)}, {D21})
        primera = zonas[3][0]
        self.assertEqual({k: primera[k] for k in "ndpt"}, {"n": 3, "d": "Lima", "p": "Huaral", "t": "Ihuari"})
        self.assertEqual(json.loads(primera["g"]), FEATURES_3[0]["geometry"])
        self.assertEqual({f["d"] for f in zonas[3]}, {"Lima", "Piura"})
        self.assertEqual(conn.params(tarea.SQL_DIA),
                         [{"fecha": D21, "estado": "con_zonas", "poligonos": 65, "descartados": 0, "ahora": AHORA}])
        # el aviso de hoy ya salió: el de ayer queda leído hasta su fin
        self.assertEqual(conn.params(tarea.SQL_CONFIRMAR), [{"fechas": [D20], "ahora": AHORA}])
        self.assertEqual({k: resumen[k] for k in CLAVES_RESUMEN - {"atribucion"}}, {
            "via": "geoserver", "fecha": "2026-12-21", "estado": "con_zonas", "poligonos": 65, "nivel_max": 3,
            "distritos": 22, "km2": 1520.3, "rige": "2026-12-21", "rige_estado": "con_zonas", "descargado": True,
            "descartados": {}, "sin_nombre": 0, "purgados": 0, "fallas": [], "avisos": []})

    def test_el_mismo_aviso_solo_se_confirma(self):
        guardados = {D20: _guardado(), D21: _guardado(poligonos=673, distritos=124, nivel_max=3, km2=14265.5)}
        conn, red, resumen = self.correr(red=_Red(sondeos=[SONDEO]), conn=_Conexion(guardados=guardados))
        self.assertEqual(red.que(), ["sondeo"])
        self.assertEqual(conn.escritura(), [tarea.SQL_CANDADO, tarea.SQL_CONFIRMAR, tarea.SQL_PURGA, SQL_LATIDO])
        self.assertEqual(conn.params(tarea.SQL_CONFIRMAR), [{"fechas": [D21, D20], "ahora": AHORA}])
        self.assertEqual((resumen["estado"], resumen["poligonos"], resumen["distritos"], resumen["nivel_max"],
                          resumen["km2"], resumen["descargado"], resumen["sin_nombre"]),
                         ("con_zonas", 673, 124, 3, 14265.5, False, None))

    def test_antes_de_las_13_rige_el_de_ayer(self):
        ahora = _lima(22, 10)
        conn, red, resumen = self.correr(red=_Red(sondeos=[SONDEO]), conn=_Conexion(guardados={D21: _guardado()}),
                                         ahora=ahora)
        self.assertEqual(red.que(), ["sondeo"])
        self.assertEqual(conn.params(tarea.SQL_CONFIRMAR), [{"fechas": [D21], "ahora": ahora}])
        self.assertEqual((resumen["fecha"], resumen["rige"], resumen["rige_estado"]),
                         ("2026-12-21", "2026-12-21", "con_zonas"))

    def test_el_de_ayer_se_lee_si_falta(self):
        # a la 1 a. m. la capa sigue con el de ayer, que rige y no se llegó a guardar
        ahora = _lima(22, 1)
        conn, red, resumen = self.correr(conn=_Conexion(), ahora=ahora)
        self.assertEqual(red.que(), ["sondeo", "nivel 2", "nivel 3", "nivel 4", "sondeo"])
        self.assertEqual(conn.params(tarea.SQL_DIA),
                         [{"fecha": D21, "estado": "con_zonas", "poligonos": 65, "descartados": 0, "ahora": ahora}])
        self.assertEqual(conn.params(tarea.SQL_CONFIRMAR), [])
        self.assertEqual((resumen["rige"], resumen["rige_estado"]), ("2026-12-21", "con_zonas"))

    def test_un_aviso_corregido_se_vuelve_a_bajar(self):
        for guardado in (_guardado(poligonos=60), _guardado("sin_zonas")):
            with self.subTest(guardado.estado):
                conn, red, resumen = self.correr(conn=_Conexion(guardados={D21: guardado}))
                self.assertEqual(red.que()[-1], "sondeo")
                self.assertEqual(conn.escritura()[:3], [tarea.SQL_CANDADO, tarea.SQL_BORRAR, tarea.SQL_ZONAS])
                self.assertEqual(conn.params(tarea.SQL_DIA)[0]["poligonos"], 65)
                self.assertEqual(conn.params(tarea.SQL_CONFIRMAR), [])   # lo de antes no se confirma
                self.assertEqual(resumen["estado"], "con_zonas")

    def test_el_aviso_de_hoy_confirma_el_de_ayer(self):
        ahora = _lima(22, 14)
        red = _Red(sondeos=[_del_22(SONDEO_65)], niveles={n: _del_22(d) for n, d in NIVELES_65.items()})
        conn, _, resumen = self.correr(red=red, conn=_Conexion(guardados={D21: _guardado()}), ahora=ahora)
        self.assertEqual(conn.params(tarea.SQL_BORRAR), [{"fecha": D22}])
        self.assertEqual(conn.params(tarea.SQL_CONFIRMAR), [{"fechas": [D21], "ahora": ahora}])
        self.assertEqual((resumen["fecha"], resumen["rige"], resumen["rige_estado"]),
                         ("2026-12-22", "2026-12-22", "con_zonas"))

    def test_aviso_vencido_no_se_baja(self):
        casos = [
            # (ahora, sondeo, falla)
            (_lima(22, 13, 30), SONDEO, []),
            (_lima(22, 15), SONDEO, ["atrasado"]),
            (_lima(23, 9), SONDEO, ["atrasado"]),   # el de antes de ayer
        ]
        for ahora, sondeo, fallas in casos:
            with self.subTest(ahora=ahora):
                guardados = {D21: _guardado()} if ahora.astimezone(HORA_PERU).day == 22 else {}
                conn, red, resumen = self.correr(red=_Red(sondeos=[sondeo]), conn=_Conexion(guardados=guardados),
                                                 ahora=ahora)
                self.assertEqual(red.que(), ["sondeo"])
                self.assertEqual(conn.escritura(), [tarea.SQL_CANDADO, tarea.SQL_PURGA, SQL_LATIDO])
                self.assertEqual(resumen["fallas"], fallas)
                self.assertIn("todavía no sale el de hoy", resumen["avisos"][0])
                self.assertIsNone(resumen["rige_estado"])
                self.assertEqual(resumen["fecha"], "2026-12-21")

    def test_la_capa_cambia_mientras_se_lee(self):
        otro_sondeo = _Red(sondeos=[SONDEO_65, _sondeo(80)])
        otra_fecha = _Red(niveles={**NIVELES_65, 3: _del_22(NIVEL3)})
        for nombre, red, pedidos in (("segundo sondeo", otro_sondeo, ["sondeo", "nivel 2", "nivel 3", "nivel 4",
                                                                     "sondeo"]),
                                     ("nivel de otra fecha", otra_fecha, ["sondeo", "nivel 2", "nivel 3"])):
            for ahora, fallas in ((_lima(21, 12, 30), []), (_lima(21, 16), ["cambio"])):
                with self.subTest(nombre, ahora=ahora):
                    red.pedidos.clear()
                    red.sondeos = [SONDEO_65, _sondeo(80)] if red is otro_sondeo else [SONDEO_65]
                    conn, _, resumen = self.correr(red=red, conn=_Conexion(guardados={D20: _guardado()}), ahora=ahora)
                    self.assertEqual(red.que(), pedidos)
                    self.assertEqual(resumen["fallas"], fallas)
                    self.assertIn("cambió mientras se leía", resumen["avisos"][0])
                    # no se guarda nada a medias; el de ayer, que ya no cambia, sigue confirmado
                    self.assertEqual(conn.escritura(),
                                     [tarea.SQL_CANDADO, tarea.SQL_CONFIRMAR, tarea.SQL_PURGA, SQL_LATIDO])
                    self.assertEqual(conn.params(tarea.SQL_CONFIRMAR)[0]["fechas"], [D20])
                    self.assertFalse(resumen["descargado"])
                    self.assertIsNone(resumen["estado"])

    def test_niveles_que_no_suman_el_total(self):
        # un polígono de nivel 1 u otro valor no viene en ningún filtro: la suma no cuadra
        conn, red, resumen = self.correr(red=_Red(sondeos=[SONDEO]))
        self.assertEqual(red.que(), ["sondeo", "nivel 2", "nivel 3", "nivel 4", "sondeo"])
        self.assertEqual(resumen["fallas"], ["capa"])
        self.assertIn("suman 65 polígonos y la capa tiene 673", resumen["avisos"][0])
        self.assertNotIn(tarea.SQL_ZONAS, conn.sentencias())
        self.assertNotIn(tarea.SQL_DIA, conn.sentencias())

    def test_un_nivel_que_falla(self):
        casos = [
            # (nombre, respuesta del nivel 3, pedidos del nivel 3, esperas, texto)
            ("caído: un reintento", _caida(), 2, [2], "URLError"),
            ("error de la GeoServer", XML, 1, [], "no es JSON"),
            ("recortado", _fc(FEATURES_3[:50], total=55), 1, [], "respuesta recortada"),
            ("filtro que no funcionó", _fc(_features(nivel=2, cuantos=3)), 1, [], "el filtro no funcionó"),
        ]
        for nombre, respuesta, veces, esperas, texto in casos:
            with self.subTest(nombre):
                red = _Red(niveles={**NIVELES_65, 3: respuesta})
                conn, _, resumen = self.correr(red=red)
                self.assertEqual(red.que(), ["sondeo", "nivel 2"] + ["nivel 3"] * veces)
                self.assertEqual(self.esperas, esperas)
                self.assertEqual(resumen["fallas"], ["capa"])
                self.assertIn("nivel 3", resumen["avisos"][0])
                self.assertIn(texto, resumen["avisos"][0])
                self.assertNotIn(tarea.SQL_ZONAS, conn.sentencias())
                self.assertFalse(resumen["descargado"])

    def test_plazo(self):
        # cada lectura del reloj avanza `paso` s; pasados PLAZO_S no se empieza otro pedido
        for paso, pedidos in ((100, ["sondeo", "nivel 2"]), (50, ["sondeo", "nivel 2", "nivel 3", "nivel 4"])):
            with self.subTest(paso=paso):
                conn, red, resumen = self.correr(reloj=_Reloj(paso))
                self.assertEqual(red.que(), pedidos)
                self.assertEqual(resumen["fallas"], ["plazo"])
                self.assertIn(f"más de {tarea.PLAZO_S} s", resumen["avisos"][0])
                self.assertNotIn(tarea.SQL_ZONAS, conn.sentencias())

    def test_segundo_sondeo_caido(self):
        conn, red, resumen = self.correr(red=_Red(sondeos=[SONDEO_65, _caida()]))
        self.assertEqual(red.que(), ["sondeo", "nivel 2", "nivel 3", "nivel 4", "sondeo", "sondeo"])
        self.assertEqual(resumen["fallas"], ["sondeo"])
        self.assertIn("el segundo no respondió", resumen["avisos"][0])
        self.assertNotIn(tarea.SQL_ZONAS, conn.sentencias())

    def test_poligonos_descartados_y_lo_demas_se_guarda(self):
        features = json.loads(NIVEL3)["features"]
        features[0]["geometry"] = None
        features[1]["geometry"]["coordinates"] = [[[[y, x] for x, y in anillo] for anillo in pol]
                                                  for pol in features[1]["geometry"]["coordinates"]]
        conn, red, resumen = self.correr(red=_Red(niveles={**NIVELES_65, 3: _fc(features)}))
        self.assertEqual(resumen["fallas"], ["geometria"])
        self.assertEqual(resumen["descartados"], {"sin polígono": 1, "fuera del Perú": 1})
        self.assertIn("capa: polígonos descartados: fuera del Perú (1), sin polígono (1); lo demás se guardó",
                      resumen["avisos"])
        self.assertEqual({n: len(f) for n, f in self.zonas(conn).items()}, {2: 10, 3: 53})
        # el total de la capa y cuántos de esos quedaron fuera: las corridas siguientes lo repiten
        self.assertEqual({k: conn.params(tarea.SQL_DIA)[0][k] for k in ("poligonos", "descartados")},
                         {"poligonos": 65, "descartados": 2})
        self.assertEqual(resumen["estado"], "con_zonas")
        self.assertTrue(resumen["descargado"])

    def test_un_aviso_guardado_incompleto_sigue_en_falla(self):
        # la capa no cambió (mismo total): no se vuelve a bajar, pero lo guardado sigue sin 2 de sus 65 polígonos
        guardados = {D20: _guardado(), D21: _guardado(poligonos=65, distritos=21, descartados=2)}
        conn, red, resumen = self.correr(conn=_Conexion(guardados=guardados))
        self.assertEqual(red.que(), ["sondeo"])
        self.assertEqual(conn.escritura(), [tarea.SQL_CANDADO, tarea.SQL_CONFIRMAR, tarea.SQL_PURGA, SQL_LATIDO])
        self.assertEqual(conn.params(tarea.SQL_CONFIRMAR), [{"fechas": [D21, D20], "ahora": AHORA}])
        self.assertEqual(resumen["fallas"], ["geometria"])
        self.assertEqual(resumen["avisos"], ["capa: el aviso guardado deja fuera 2 de sus 65 polígonos (sin geometría "
                                             "usable): no están en el mapa ni en quebrada_en"])
        self.assertEqual((resumen["estado"], resumen["descargado"], resumen["descartados"]), ("con_zonas", False, {}))
        # completo, la misma corrida queda limpia
        guardados[D21] = _guardado(poligonos=65, distritos=21)
        _, _, resumen = self.correr(conn=_Conexion(guardados=guardados))
        self.assertEqual((resumen["fallas"], resumen["avisos"]), ([], []))

    def test_nombres_que_faltan_o_no_se_conocen(self):
        features = _features(nivel=2, cuantos=10)
        features[0]["properties"]["nombdist"] = ""
        features[1]["properties"]["nombdep"] = "XYZ"
        features[2]["properties"]["nombdep"] = "ANCASH"
        features[3]["properties"]["nombdep"] = "XYZ"
        conn, _, resumen = self.correr(red=_Red(niveles={**NIVELES_65, 2: _fc(features)}))
        self.assertEqual(resumen["fallas"], [])
        self.assertEqual(resumen["sin_nombre"], 1)
        self.assertEqual(resumen["avisos"], ["capa: 1 polígonos sin departamento, provincia o distrito (se guardan "
                                             "igual)", "departamento desconocido: 'Xyz' (queda como viene)"])
        filas = self.zonas(conn)[2]
        self.assertEqual([f["d"] for f in filas[:4]], ["Lima", "Xyz", "Áncash", "Xyz"])
        self.assertEqual(filas[0]["t"], "")
        [p2, _] = conn.params(tarea.SQL_ZONAS)
        self.assertIn('"Áncash"', p2["poligonos"])   # sin escapar

    def test_capa_vacia_con_el_aviso_de_24h_de_hoy(self):
        # desde las 15:00: el de quebradas ya tuvo que salir
        ahora = _lima(21, 15, 10)
        conn, red, resumen = self.correr(red=_Red(sondeos=[VACIA]), conn=_Conexion(guardados={D20: _guardado()},
                                                                                     totales=(0, None, 0.0)),
                                         ahora=ahora)
        self.assertEqual(red.pedidos, [("sondeo", senamhi_avisos.MAX_LIVIANO_BYTES, False),
                                       ("control", senamhi_avisos.MAX_LIVIANO_BYTES, False)])
        self.assertEqual(conn.escritura(), [tarea.SQL_CANDADO, tarea.SQL_BORRAR, tarea.SQL_DIA, tarea.SQL_CONFIRMAR,
                                            tarea.SQL_PURGA, SQL_LATIDO])
        self.assertEqual(conn.params(tarea.SQL_DIA),
                         [{"fecha": D21, "estado": "sin_zonas", "poligonos": 0, "descartados": 0, "ahora": ahora}])
        self.assertEqual(conn.params(tarea.SQL_CONFIRMAR), [{"fechas": [D20], "ahora": ahora}])
        self.assertEqual({k: resumen[k] for k in ("fecha", "estado", "poligonos", "distritos", "nivel_max", "km2",
                                                  "rige_estado", "descargado", "fallas", "avisos")},
                         {"fecha": "2026-12-21", "estado": "sin_zonas", "poligonos": 0, "distritos": 0,
                          "nivel_max": None, "km2": 0.0, "rige_estado": "sin_zonas", "descargado": False,
                          "fallas": [], "avisos": []})

    def test_sin_zonas_ya_guardado_se_confirma(self):
        conn, red, resumen = self.correr(red=_Red(sondeos=[VACIA]),
                                         conn=_Conexion(guardados={D21: _guardado("sin_zonas")}))
        self.assertEqual(red.que(), ["sondeo", "control"])
        self.assertEqual(conn.escritura(), [tarea.SQL_CANDADO, tarea.SQL_CONFIRMAR, tarea.SQL_PURGA, SQL_LATIDO])
        self.assertEqual(conn.params(tarea.SQL_CONFIRMAR), [{"fechas": [D21], "ahora": AHORA}])
        self.assertEqual((resumen["estado"], resumen["distritos"], resumen["km2"]), ("sin_zonas", 0, 0.0))

    def test_capa_vacia_nunca_es_calma(self):
        con_zonas = {D21: _guardado()}
        casos = [
            # (nombre, ahora, control, guardados, pedidos del control, fallas)
            ("24 h de hoy, antes de las 15", _lima(21, 14), CONTROL, {}, 1, []),
            ("24 h de hoy, a las 9", _lima(21, 9), CONTROL, {}, 1, []),
            ("con zonas guardadas", _lima(21, 16), CONTROL, con_zonas, 1, ["vacia"]),
            ("con zonas guardadas, renovando", _lima(21, 12), CONTROL, con_zonas, 1, []),
            ("el de ayer sin leer", _lima(21, 10), _sondeo(8, fecha="2026-12-20Z"), {}, 1, ["vacia"]),
            ("el de ayer sin leer, renovando", _lima(21, 12), _sondeo(8, fecha="2026-12-20Z"), {}, 1, []),
            ("todavía no sale el de hoy", _lima(21, 13, 30), _sondeo(8, fecha="2026-12-20Z"), {}, 1, []),
            ("atrasado", _lima(21, 15), _sondeo(8, fecha="2026-12-20Z"), {}, 1, ["atrasado"]),
            ("control de mañana", _lima(21, 23), _sondeo(8, fecha="2026-12-22Z"), {}, 1, ["control"]),
            ("control caído", _lima(21, 14), _caida(), {}, 2, ["control"]),
            ("control con error", _lima(21, 14), XML, {}, 1, ["control"]),
            ("control vacío", _lima(21, 14), VACIA, {}, 1, ["control"]),
        ]
        for nombre, ahora, control, guardados, veces, fallas in casos:
            with self.subTest(nombre):
                red = _Red(sondeos=[VACIA], control=control)
                conn, _, resumen = self.correr(red=red, conn=_Conexion(guardados=guardados), ahora=ahora)
                self.assertEqual(red.que(), ["sondeo"] + ["control"] * veces)
                self.assertEqual(resumen["fallas"], fallas)
                self.assertEqual(len(resumen["avisos"]), 1)
                self.assertNotIn(tarea.SQL_BORRAR, conn.sentencias())
                self.assertNotIn(tarea.SQL_DIA, conn.sentencias())
                self.assertNotIn(tarea.SQL_CONFIRMAR, conn.sentencias())
                self.assertNotEqual(resumen["estado"], "sin_zonas")

    def test_ayer_sin_zonas_y_el_de_hoy_todavia_no_sale(self):
        # Ayer no hubo zonas, así que la capa sigue vacía; el aviso de 24 h de hoy ya salió (a las 11:00 el
        # 21-12-2026) y el de quebradas sale después (~13:48). Antes de las 15:00 eso no es 'sin_zonas'.
        for ahora in (_lima(21, 11, 45), _lima(21, 13, 30), _lima(21, 14, 50)):
            with self.subTest(ahora=ahora):
                conn, red, resumen = self.correr(red=_Red(sondeos=[VACIA]),
                                                 conn=_Conexion(guardados={D20: _guardado("sin_zonas")}), ahora=ahora)
                self.assertEqual(red.que(), ["sondeo", "control"])
                self.assertNotIn(tarea.SQL_DIA, conn.sentencias())
                # el de ayer ya no cambia: sigue leído hasta las 13:00
                self.assertEqual(conn.params(tarea.SQL_CONFIRMAR), [{"fechas": [D20], "ahora": ahora}])
                self.assertEqual((resumen["fallas"], resumen["fecha"], resumen["estado"]), ([], "2026-12-21", None))
                self.assertIn("no se da por 'sin_zonas' antes de las 15:00", resumen["avisos"][0])
                self.assertEqual(resumen["rige_estado"], "sin_zonas" if ahora.astimezone(HORA_PERU).hour < 13 else None)

    def test_capa_vacia_con_el_de_ayer_sin_zonas(self):
        ahora = _lima(21, 10)
        conn, _, resumen = self.correr(red=_Red(sondeos=[VACIA], control=_sondeo(8, fecha="2026-12-20Z")),
                                       conn=_Conexion(guardados={D20: _guardado("sin_zonas")}), ahora=ahora)
        self.assertEqual(conn.params(tarea.SQL_CONFIRMAR), [{"fechas": [D20], "ahora": ahora}])
        self.assertEqual((resumen["fecha"], resumen["estado"], resumen["rige"], resumen["rige_estado"]),
                         ("2026-12-20", "sin_zonas", "2026-12-20", "sin_zonas"))

    def test_sondeo_que_falla(self):
        casos = [
            # (nombre, respuesta, pedidos, esperas, texto, via, polígonos)
            ("caído: un reintento", _caida(), 2, [2], "URLError", None, None),
            ("error de la GeoServer", XML, 1, [], "no es JSON", None, None),
            ("de mañana", _sondeo(10, fecha="2026-12-22Z"), 1, [], "de mañana", "geoserver", 10),
        ]
        for nombre, respuesta, veces, esperas, texto, via, poligonos in casos:
            with self.subTest(nombre):
                red = _Red(sondeos=[respuesta])
                conn, _, resumen = self.correr(red=red, conn=_Conexion(guardados={D20: _guardado()}),
                                               ahora=_lima(21, 23))
                self.assertEqual(red.que(), ["sondeo"] * veces)
                self.assertEqual(self.esperas, esperas)
                self.assertEqual(resumen["fallas"], ["sondeo"])
                self.assertIn(texto, resumen["avisos"][0])
                self.assertEqual(conn.escritura(), [tarea.SQL_CANDADO, tarea.SQL_PURGA, SQL_LATIDO])
                self.assertEqual((resumen["fecha"], resumen["estado"], resumen["rige_estado"]), (None, None, None))
                self.assertEqual((resumen["via"], resumen["poligonos"]), (via, poligonos))

    def test_via_y_purga(self):
        _, _, resumen = self.correr(red=_Red(sondeos=[_caida()]), conn=_Conexion(purgados=3))
        self.assertEqual((resumen["via"], resumen["purgados"]), (None, 3))
        _, _, resumen = self.correr(red=_Red(sondeos=[SONDEO]), conn=_Conexion(guardados={D21: _guardado()}))
        self.assertEqual(resumen["via"], "geoserver")

    def test_nunca_toca_el_semaforo(self):
        # escribe solo en sus tablas y en el latido
        for nombre in ("SQL_BORRAR", "SQL_ZONAS", "SQL_DIA", "SQL_CONFIRMAR", "SQL_PURGA"):
            sql = getattr(tarea, nombre)
            tablas = set(re.findall(r"\b(?:insert into|(?<!do )update|delete from)\s+(\w+)", sql))
            self.assertTrue(tablas, nombre)
            self.assertLessEqual(tablas, {"aviso_quebrada", "aviso_quebrada_nivel", "aviso_quebrada_dia"}, nombre)
        for archivo in ("titular.py", "push.py"):
            texto = (RAIZ / "backend" / "ingesta" / archivo).read_text(encoding="utf-8")
            self.assertNotIn("quebrada_", texto, archivo)
        # ni degrada el semáforo en el snapshot (backend/snapshot.py necesita httpx y redis: se lee el texto)
        texto = (RAIZ / "backend" / "snapshot.py").read_text(encoding="utf-8")
        self.assertNotIn("quebradas", re.search(r"^SEMAFORO = \(([^)]*)\)", texto, re.M).group(1))
        self.assertNotIn("quebradas", re.search(r"^FALLAS_CRITICAS = \{(.*?)^\}", texto, re.M | re.S).group(1))


# ---------------------------------------------------------------------------------------
# Sentencias de la tarea
# ---------------------------------------------------------------------------------------
class TestSqlZonas(unittest.TestCase):
    """SQL_ZONAS necesita PostGIS: se revisa el texto (medido aparte con los días del archivo)."""

    def setUp(self):
        self.sql = re.sub(r"\s+", " ", tarea.SQL_ZONAS)

    def test_ningun_distrito_marcado_se_pierde(self):
        # las astillas de menos de 1 ha salen, pero la parte mayor de cada distrito queda aunque sea chica:
        # el 21-12-2026 Sayan (151 m²) y Lancones (486 m²) desaparecían de quebrada_en
        self.assertIn("where st_area(p.geom::geography) >= least(%(min_m2)s, (select max(st_area(x.geom::geography)) "
                      "from st_dump(u.geom) x))", self.sql)

    def test_km2_antes_de_simplificar(self):
        # el área de la unión limpia (la de aviso_quebrada_nivel también): simplificada se corría hasta ~1 %
        self.assertIn("select %(fecha)s, l.nivel, l.departamento, l.provincia, l.distrito, "
                      "st_area(l.geom::geography) / 1e6, s.geom from limpio l", self.sql)
        self.assertNotIn("st_area(s.geom", self.sql)
        self.assertIn("st_area(u.geom::geography) / 1e6", self.sql)


@unittest.skipUnless(SUPABASE.is_dir(), "sin la carpeta supabase/")
class TestSqlDia(unittest.TestCase):
    """SQL_DIA tal cual en sqlite, con la tabla aviso_quebrada_dia de la migración (sin inicio ni fin)."""

    def setUp(self):
        [archivo] = (SUPABASE / "migrations").glob("*_aviso_quebrada.sql")
        m = re.search(r"create table if not exists public\.aviso_quebrada_dia \((.*?)\n\);",
                      archivo.read_text(encoding="utf-8"), re.S)
        columnas = "\n".join(c for c in m.group(1).splitlines() if "generated always" not in c)
        self.conn = sqlite3.connect(":memory:")
        self.addCleanup(self.conn.close)
        self.conn.create_function("greatest", 2, max)
        self.conn.create_function("least", 2, min)
        self.conn.execute(f"create table aviso_quebrada_dia ({columnas}\n)")
        self.conn.execute("create table aviso_quebrada (fecha text, nivel integer, km2 real)")
        self.conn.executemany("insert into aviso_quebrada values ('2026-12-21', ?, ?)", [(2, 1000.0), (3, 520.5)])
        self.sql = re.sub(r"%\((\w+)\)s", r":\1", tarea.SQL_DIA)

    def dia(self, hora: str, poligonos=65, descartados=0):
        return self.conn.execute(self.sql, {"fecha": "2026-12-21", "estado": "con_zonas", "poligonos": poligonos,
                                            "descartados": descartados, "ahora": f"2026-12-21T{hora}+00:00"}).fetchall()

    def fila(self):
        return self.conn.execute("select poligonos, descartados, distritos, nivel_max, km2, visto_desde, visto_hasta "
                                 "from aviso_quebrada_dia").fetchall()

    def test_dos_corridas_que_se_pisan(self):
        # A empezó a las 19:00:00 y se trabó bajando; B empezó a las 19:00:40 y escribió primero. Cuando A
        # escribe (el candado la hizo esperar), con su `ahora` anterior, no viola visto_hasta >= visto_desde.
        self.assertEqual(self.dia("19:00:40"), [(2, 3, 1520.5)])
        self.assertEqual(self.dia("19:00:00"), [(2, 3, 1520.5)])
        self.assertEqual(self.fila(), [(65, 0, 2, 3, 1520.5, "2026-12-21T19:00:00+00:00", "2026-12-21T19:00:40+00:00")])
        # con otro total (A leyó otra capa) visto_desde vuelve a empezar, y visto_hasta no retrocede
        self.dia("19:00:20", poligonos=60)
        self.assertEqual(self.fila()[0][5:], ("2026-12-21T19:00:20+00:00", "2026-12-21T19:00:40+00:00"))

    def test_visto_desde_y_hasta(self):
        self.dia("19:00:00")
        self.dia("19:30:00")   # el mismo aviso: visto_desde se queda
        self.assertEqual(self.fila()[0][5:], ("2026-12-21T19:00:00+00:00", "2026-12-21T19:30:00+00:00"))
        self.dia("20:00:00", poligonos=70)   # otro: vuelve a empezar
        self.assertEqual(self.fila()[0][5:], ("2026-12-21T20:00:00+00:00", "2026-12-21T20:00:00+00:00"))

    def test_descartados(self):
        self.dia("19:00:00", descartados=2)
        self.assertEqual(self.fila()[0][:2], (65, 2))
        self.dia("19:30:00")   # bajado de nuevo y completo
        self.assertEqual(self.fila()[0][:2], (65, 0))
        with self.assertRaisesRegex(sqlite3.IntegrityError, "descartados"):
            self.dia("20:00:00", descartados=66)


# ---------------------------------------------------------------------------------------
# Migración y schema.sql
# ---------------------------------------------------------------------------------------
def _plano(sql: str) -> str:
    """Sin comentarios, con los espacios colapsados y sin el esquema public."""
    sql = re.sub(r"--[^\n]*", "", sql)
    return re.sub(r"\s+", " ", sql).replace("public.", "").strip()


def _cuerpo(sql: str) -> str:
    """El cuerpo de la función ($$ ... $$), tal cual."""
    [cuerpo] = re.findall(r"\$\$(.*?)\$\$", sql, re.S)
    return cuerpo


def _sentencias(sql: str) -> list[str]:
    """Las sentencias, sin el cuerpo de la función ni los textos entre comillas (pueden llevar ';')."""
    plano = _plano(re.sub(r"\$\$.*?\$\$", "$$ $$", sql, flags=re.S))
    return [s.strip() for s in re.sub(r"'[^']*'", "''", plano).split(";") if s.strip()]


@unittest.skipUnless(SUPABASE.is_dir(), "sin la carpeta supabase/")
class TestMigracion(unittest.TestCase):
    def setUp(self):
        [self.archivo] = (SUPABASE / "migrations").glob("*_aviso_quebrada.sql")
        self.texto = self.archivo.read_text(encoding="utf-8")
        self.sql = _plano(self.texto)
        schema = (SUPABASE / "schema.sql").read_text(encoding="utf-8")
        self.schema_completo = schema
        # la sección K, hasta la siguiente si alguna vez la hay
        inicio = schema.index("-- K) AVISO DE ACTIVACIÓN DE QUEBRADAS DE SENAMHI")
        siguiente = re.search(r"\n-- =+\n-- [A-Z]\) ", schema[inicio:])
        self.schema_texto = schema[inicio:inicio + siguiente.start()] if siguiente else schema[inicio:]

    def test_nombre_y_orden(self):
        # va después de las que existían al escribirla
        self.assertEqual(self.archivo.name, "20261222000000_aviso_quebrada.sql")
        self.assertGreater(self.archivo.name, "20261219020000_lluvia_dia.sql")
        self.assertTrue((SUPABASE / "migrations" / "20261219020000_lluvia_dia.sql").is_file())

    def test_idempotente_y_solo_objetos_nuevos(self):
        permitidas = (r"create table if not exists aviso_quebrada(_dia|_nivel)? \(",
                      r"create index if not exists aviso_quebrada_geom_idx on aviso_quebrada using gist \(geom\)$",
                      r"comment on (table|view) aviso_quebrada(_dia|_nivel|_mapa)? is ''",
                      r"comment on function quebrada_en\(double precision, double precision\) is ''",
                      r"alter table aviso_quebrada(_dia|_nivel)? enable row level security$",
                      r"revoke all on aviso_quebrada[\w, ]+ from anon, authenticated$",
                      r"grant select on aviso_quebrada[\w, ]+ to anon, authenticated$",
                      r'drop policy if exists "lectura publica aviso quebrada( dia| nivel)?" on aviso_quebrada\w*$',
                      r'create policy "lectura publica aviso quebrada( dia| nivel)?" on aviso_quebrada\w* '
                      r"for select using \(true\)$",
                      r"create or replace view aviso_quebrada_mapa with \(security_invoker = true\) as select ",
                      r"create or replace function quebrada_en\(lon double precision default null, "
                      r"lat double precision default null\) returns table \(",
                      r"revoke all on function quebrada_en\(double precision, double precision\) "
                      r"from public, anon, authenticated$",
                      r"grant execute on function quebrada_en\(double precision, double precision\) "
                      r"to anon, authenticated$")
        sentencias = _sentencias(self.texto)
        self.assertEqual(len(sentencias), 26)
        for s in sentencias:
            self.assertTrue(any(re.match(p, s) for p in permitidas), s[:100])
        # cada política se borra antes de crearla; nada más se borra ni se escribe
        politicas = re.findall(r'create policy ("[^"]+" on \w+)', self.sql)
        self.assertEqual(len(politicas), 3)
        for p in politicas:
            self.assertIn(f"drop policy if exists {p};", self.sql)
        sin_politicas = re.sub(r'drop policy if exists "[^"]+" on \w+;', "", self.sql)
        self.assertNotRegex(sin_politicas.lower(), r"\b(drop|truncate|insert|update|delete)\b|alter view")
        self.assertIn("Idempotente", self.texto)

    def test_seguridad(self):
        for tabla in ("aviso_quebrada_dia", "aviso_quebrada", "aviso_quebrada_nivel"):
            self.assertIn(f"alter table {tabla} enable row level security", self.sql)
            self.assertIn(f"on {tabla} for select using (true)", self.sql)
        self.assertEqual(re.findall(r"\bgrant (\w+)", self.sql), ["select", "select", "execute"])   # nunca escritura
        self.assertIn("with (security_invoker = true)", self.sql)
        # la función: lectura, sin privilegios del dueño y con search_path vacío (nombres calificados)
        self.assertIn("language sql stable set search_path = '' as $$", self.sql)
        self.assertNotIn("security definer", self.sql.lower())
        self.assertIn("from public, anon, authenticated", self.sql)

    def test_funcion_con_nombres_calificados(self):
        cuerpo = re.sub(r"--[^\n]*", "", _cuerpo(self.texto))
        self.assertEqual(re.findall(r"(?<!public\.)\bst_\w+", cuerpo), [])
        self.assertEqual(re.findall(r"(?<!public\.)\baviso_quebrada\w*", cuerpo), [])
        self.assertEqual(re.findall(r"(?<!public\.)\blatido\b", cuerpo), [])
        self.assertEqual(re.findall(r"::(?!public\.)\w+", cuerpo.replace("::integer", "").replace("::date", "")), [])
        self.assertIn("operator(public.&&)", cuerpo)
        self.assertIn("public.st_dwithin(q.geom::public.geography, p.g::public.geography, 1000)", cuerpo)

    def test_tablas_sin_textos_ni_nombres_de_senamhi(self):
        for prohibida in ("descripcion", "respons", "ubigeo"):
            self.assertNotIn(prohibida, self.sql)
        self.assertIn("check (estado in ('con_zonas', 'sin_zonas'))", self.sql)
        self.assertEqual(self.sql.count("check (nivel between 2 and 4)"), 2)
        self.assertIn("check (nivel_max between 2 and 4)", self.sql)
        self.assertIn("descartados integer not null default 0,", self.sql)
        self.assertIn("check (descartados between 0 and poligonos)", self.sql)
        self.assertIn("geom geometry(MultiPolygon, 4326) not null", self.sql)
        # inicio y fin del aviso: las 13:00 de Lima de su fecha y del día siguiente
        self.assertIn("inicio timestamptz generated always as ((fecha + time '13:00') at time zone 'America/Lima') "
                      "stored", self.sql)
        self.assertIn("fin timestamptz generated always as ((fecha + 1 + time '13:00') at time zone "
                      "'America/Lima') stored", self.sql)

    def test_no_toca_el_semaforo(self):
        sin_textos = re.sub(r"'[^']*'", "''", self.sql)
        for objeto in ("alerta", "titular_zona", "push_"):
            self.assertNotIn(objeto, sin_textos, objeto)
        # latido solo se lee, en quebrada_en ('pendiente': la última corrida de la tarea, sin fallas)
        self.assertEqual(re.findall(r"\w+ latido\b[^)]*", sin_textos), ["from latido l where l.servicio = '' "])

    def test_vista_con_el_aviso_que_rige(self):
        m = re.search(r"create or replace view aviso_quebrada_mapa with \(security_invoker = true\) as select (.*?) "
                      r"from aviso_quebrada_nivel n join aviso_quebrada_dia d on d\.fecha = n\.fecha "
                      r"where d\.inicio <= now\(\) and now\(\) < d\.fin order by n\.nivel;", self.sql)
        self.assertIsNotNone(m)
        lista = re.sub(r"\([^()]*\)", "()", re.sub(r"case .*? end", "case", m.group(1)))
        nombres = tuple(c.split(" as ")[-1].split(".")[-1] for c in lista.split(", "))
        self.assertEqual(nombres, ("fecha", "numero", "nivel", "color", "inicio", "fin", "distritos", "km2",
                                   "leido_en", "geojson"))
        self.assertIn("st_asgeojson(n.geom, 4)::json as geojson", m.group(1))
        self.assertIn("extract(doy from n.fecha)::integer as numero", m.group(1))

    def test_funcion_devuelve_lo_pedido(self):
        self.assertIn("returns table ( estado text, nivel smallint, color text, distancia_m integer, departamento "
                      "text, provincia text, distrito text, fecha date, numero integer, inicio timestamptz, fin "
                      "timestamptz, leido_en timestamptz )", self.sql)
        cuerpo = _plano(_cuerpo(self.texto))
        # el aviso que rige: el de hoy desde las 13:00 de Lima
        self.assertIn("((now() at time zone 'America/Lima') - interval '13 hours')::date", cuerpo)
        self.assertIn("st_dwithin(q.geom::geography, p.g::geography, 1000)", cuerpo)
        self.assertIn("order by q.nivel desc, m limit 1", cuerpo)
        self.assertIn("d.visto_hasta >= now() - interval '90 minutes' as al_dia", cuerpo)
        # 'pendiente': sin fila del aviso que rige, de 13:00 a 15:30 y con la última corrida al día y sin fallas
        self.assertIn("select l.ts >= now() - interval '90 minutes' and l.resumen -> 'fallas' = '[]' as al_dia "
                      "from latido l where l.servicio = 'quebradas'", cuerpo)
        self.assertIn("when c.nivel is not null then 'con_zonas' when d.al_dia then d.estado "
                      "when d.estado is null and r.al_dia and now() < (v.fecha + time '15:30') at time zone "
                      "'America/Lima' then 'pendiente' else 'sin_lectura' end", cuerpo)
        self.assertIn("from vigente v left join dia d on true left join corrida r on true left join cerca c on true",
                      cuerpo)   # siempre una fila
        for estado in ("con_zonas", "sin_zonas", "pendiente", "sin_lectura"):
            self.assertIn(estado, self.texto[:self.texto.index("create table")])   # en el encabezado

    def test_distancia_cero_cubre_la_simplificacion(self):
        # El borde guardado está simplificado a TOLERANCIA_DISTRITO grados (un grado son 111,32 km a lo
        # sumo) y ST_SimplifyPreserveTopology quita además el vértice de inicio de cada anillo: un punto
        # dentro de la zona de SENAMHI puede quedar hasta el doble de la tolerancia afuera (~223 m; en 16
        # días del archivo, de sep a dic 2026, hasta 1,79 veces: 198 m). Ahí distancia_m es 0, no "a unos
        # 200 m".
        cuerpo = _plano(_cuerpo(self.texto))
        [umbral] = re.findall(r"case when c\.m <= (\d+) then 0 else round\(c\.m\)::integer end", cuerpo)
        self.assertGreaterEqual(int(umbral), 2 * tarea.TOLERANCIA_DISTRITO * 111_320)
        self.assertLess(int(umbral), 300)
        self.assertNotIn("round(c.m)::integer,", cuerpo)

    def test_schema_igual_a_la_migracion(self):
        # mismas tablas, índice, vista, función, políticas, permisos y comentarios
        def comparable(sql):
            sql = re.sub(r"\bif not exists |\bor replace ", "", sql)
            return {s for s in _sentencias(sql) if not s.startswith("drop policy")}

        def permisos(sentencias):
            salida = set()
            for s in sentencias:
                m = re.match(r"(revoke all on|grant select on) ([\w, ]+) (from|to) (.+)$", s)
                if m and not s.startswith(("revoke all on function", "grant execute")):
                    salida |= {(m.group(1), objeto, m.group(4)) for objeto in m.group(2).split(", ")}
            return salida

        migracion = comparable(self.texto)
        schema = comparable(self.schema_texto)
        self.assertEqual(permisos(migracion), permisos(schema))
        tablas = {s for s in migracion if not re.match(r"(revoke all on|grant select on) aviso", s)}
        self.assertEqual(tablas, {s for s in schema if not re.match(r"(revoke all on|grant select on) aviso", s)})
        self.assertEqual(_cuerpo(self.texto), _cuerpo(self.schema_texto))
        self.assertIn("K) aviso de activación de quebradas de SENAMHI", self.schema_completo)
        self.assertIn("20261222000000 aviso_quebrada  (pendiente de aplicar)", self.schema_completo)


# ---------------------------------------------------------------------------------------
# Celery
# ---------------------------------------------------------------------------------------
class TestCelery(unittest.TestCase):
    """
    celery no está instalado fuera del contenedor: los límites y la programación están en backend/tareas.py
    (sin celery; test_operacion revisa la tabla entera) y de celery_app se revisa el texto.
    """

    def setUp(self):
        self.texto = (RAIZ / "backend" / "celery_app.py").read_text(encoding="utf-8")

    def test_tarea_y_programacion(self):
        t = tareas.TAREAS["quebradas"]
        # cada 30 min, la primera al arrancar (Programador), y la programa todo worker con 'todas'
        self.assertEqual((t.nombre_celery, t.intervalo_s, t.arranque_s, t.opcional),
                         ("backend.celery_app.quebradas", 1800, 0, False))
        self.assertIn("quebradas", tareas.leer_tareas("todas")[0])
        self.assertLess(t.expira_s, t.intervalo_s)
        self.assertIn('@_tarea("quebradas")\ndef quebradas():\n    from backend.ingesta.quebradas import actualizar\n'
                      "    return actualizar()", self.texto.replace("\r\n", "\n"))
        self.assertIn("  - quebradas:", self.texto)   # en la lista de tareas del docstring

    def test_el_latido_cabe_en_el_limite(self):
        # Peor caso: un pedido colgado (INTENTOS intentos) que empieza justo antes de PLAZO_S; después no
        # empieza ninguno más, y la escritura del día más cargado (~20 s) tiene que caber antes del soft.
        pedido = senamhi_avisos.peor_s(fuente.INTENTOS)
        soft = tareas.TAREAS["quebradas"].soft_s
        self.assertGreaterEqual(soft, tarea.PLAZO_S + pedido + 120, (soft, tarea.PLAZO_S, pedido))
        # con la capa vacía, el sondeo y el control (sin plazo entre ellos) colgados los dos
        self.assertGreaterEqual(soft, 2 * pedido + 120)


if __name__ == "__main__":
    unittest.main()
