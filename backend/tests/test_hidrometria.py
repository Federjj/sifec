"""
Red hidrométrica de SENAMHI (API del Observatorio): lista de monitoreo, reporte diario, detalle de
estación y resumen leídos de muestras reales (18-12-2026), validación, niveles de alerta, nombres de
río, horas de Perú, los reportes que hacen falta (el de las 23:00 de ayer de madrugada), el catálogo
de detalles, el departamento y la tarea 'hidrometria' con la red y la BD simuladas; además el texto de
la migración, de schema.sql y de celery_app. Sin red ni psycopg: solo librería estándar.
"""
import io
import json
import logging
import re
import sqlite3
import unittest
import urllib.error
import urllib.parse
from collections import Counter
from contextlib import contextmanager
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
from unittest import mock

from backend import tareas
from backend.connectors import _http
from backend.connectors import senamhi_avisos
from backend.connectors import senamhi_hidrometria as fuente
from backend.connectors.senamhi import HORA_PERU
from backend.ingesta import hidrometria as tarea
from backend.ingesta.guardar import SQL_LATIDO

RAIZ = Path(__file__).resolve().parents[2]
MUESTRAS = Path(__file__).parent / "muestras"
SUPABASE = RAIZ / "supabase"   # no está en la imagen del worker


def _muestra(nombre: str) -> bytes:
    return (MUESTRAS / f"senamhi_api_hidrometria_{nombre}.json").read_bytes()


# Respuestas reales, sin tocar. La lista y el reporte de las 19:00 se bajaron juntos el 18-12-2026 a las
# 19:29 (hora de Perú), como los pide la tarea.
ESTACIONES = _muestra("estaciones")           # 144 estaciones
REPORTE_19 = _muestra("reporte_19h")          # 18-12-2026 19:00: 76 filas, 74 con valor
REPORTE_00 = _muestra("reporte_00h")          # 18-12-2026 00:00: 34 con valor (las que leen a las 00:00)
REPORTE_VACIO = _muestra("reporte_vacio")     # 20-12-2026 10:00 (futuro): las 76 filas en -999
RESUMEN = _muestra("resumen")                 # widget del observatorio (144, 2 en amarillo)
# Capa g_dbphisis:estaciones_monitoreo del GeoServer (respaldo), 21-12-2026 a las 14:02 de Lima: las 145 estaciones
# (las 144 de la lista y TAMSHIYACU) con sus propiedades útiles; la última lectura es de las 13:00.
CAPA = (MUESTRAS / "senamhi_geoserver_estaciones_20261221.json").read_bytes()
AHORA_CAPA = datetime(2026, 12, 21, 19, 2, tzinfo=timezone.utc)   # 14:02 de Lima
DETALLE_SAUZAL = _muestra("estacion_105136")
DETALLE_CABO_INGA = _muestra("estacion_47E01126")
INEXISTENTE = _muestra("estacion_inexistente")   # HTTP 404 con status false
ERROR = _muestra("error")                     # reporte pedido sin 'time': status false con validations

AHORA = datetime(2026, 12, 19, 0, 29, tzinfo=timezone.utc)   # 18-12-2026 19:29 en Lima
MEDIANOCHE = datetime(2026, 12, 18, 5, 10, tzinfo=timezone.utc)   # 18-12-2026 00:10 en Lima
D17, D18 = date(2026, 12, 17), date(2026, 12, 18)


def _peru(*args) -> datetime:
    return datetime(*args, tzinfo=HORA_PERU)


def _datos(cuerpo: bytes):
    return json.loads(cuerpo.decode("utf-8"))["data"]


def _sobre(data, status=True) -> bytes:
    return json.dumps({"status": status, "message": "Operación exitosa", "data": data, "trace": "x",
                       "validations": []}).encode("utf-8")


def _lista(cambios: dict | None = None, todas: dict | None = None, quitar=()) -> bytes:
    """La lista real con cambios por código ({codigo: {campo: valor}}) o en todas las estaciones."""
    datos = []
    for e in _datos(ESTACIONES):
        if e["code"] in quitar:
            continue
        datos.append({**e, **(todas or {}), **(cambios or {}).get(e["code"], {})})
    return _sobre(datos)


def _reporte(cambios: dict) -> bytes:
    """El reporte real de las 19:00 con cambios por código."""
    return _sobre([{**r, **cambios.get(r["stationId"], {})} for r in _datos(REPORTE_19)])


def _detalle(codigo: str, cuerpo: str | None = "RÍO PRUEBA") -> bytes:
    return _sobre({"code": codigo, "name": f"EST {codigo}", "fullName": f"EST {codigo}", "automaticCode": None,
                   "conventionalCode": None, "levelType": None, "waterBodyType": "RÍO", "waterBody": cuerpo,
                   "sector": "CENTRO", "latitude": -10.0, "longitude": -76.0})


_ERRORES: list = []   # se cierran al final (un HTTPError abierto avisa con ResourceWarning)


def _http_error(url: str, codigo: int, cuerpo: bytes = b"") -> urllib.error.HTTPError:
    error = urllib.error.HTTPError(url, codigo, "Error", {}, io.BytesIO(cuerpo))
    _ERRORES.append(error)
    return error


def tearDownModule():
    for error in _ERRORES:
        error.close()


CODIGOS_LISTA = sorted(e["code"] for e in _datos(ESTACIONES))
CODIGOS_REPORTE = {r["stationId"] for r in _datos(REPORTE_19)}
FUERA_DEL_REPORTE = [c for c in CODIGOS_LISTA if c not in CODIGOS_REPORTE]   # 69: su río sale del detalle
CON_VALOR_00 = {r["stationId"] for r in _datos(REPORTE_00) if r["value"] > -999}   # 34 que leen a las 00:00


def _lista_de_medianoche() -> bytes:
    """
    La lista como estaría el 18-12 a las 00:10: las 34 que ya leyeron a las 00:00 en esa hora; las que
    el 18 leían cada hora (lastDate 10:00 a 19:00), todavía en las 22:00 o 23:00 del 17 (llegan con 1 o
    2 h de atraso); las convencionales del 18 (06:00 y 07:00), un día antes; las más viejas, igual.
    """
    cambios = {}
    for e in _datos(ESTACIONES):
        dia, hora = e["lastDate"][:10], int(e["lastDate"][11:13])
        if e["code"] in CON_VALOR_00:
            cambios[e["code"]] = {"lastDate": "2026-12-18T00:00:00"}
        elif dia == "2026-12-18" and hora >= 10:
            cambios[e["code"]] = {"lastDate": f"2026-12-17T{22 + hora % 2}:00:00"}
        elif dia == "2026-12-18":
            cambios[e["code"]] = {"lastDate": f"2026-12-17T{hora:02d}:00:00"}
    return _lista(cambios)


# ---------------------------------------------------------------------------------------
# Lista de monitoreo
# ---------------------------------------------------------------------------------------
class TestLista(unittest.TestCase):
    def test_muestra_real(self):
        estaciones, avisos = fuente.parse_estaciones(ESTACIONES, AHORA)
        self.assertEqual(avisos, [])
        self.assertEqual(len(estaciones), 144)
        self.assertEqual(Counter(e.nivel_alerta for e in estaciones), {"normal": 142, "amarillo": 2})
        self.assertEqual(Counter(e.variable for e in estaciones), {"FLOW": 79, "LEVEL": 46, "BOTH": 19})
        self.assertEqual({e.zona for e in estaciones}, {f"{n:02d}" for n in range(1, 14)})
        self.assertFalse(any(e.nivel_desconocido for e in estaciones))
        por = {e.codigo: e for e in estaciones}
        sauzal = por["105136"]
        self.assertEqual((sauzal.nombre, sauzal.lat, sauzal.lon, sauzal.variable),
                         ("SAUZAL", -5.77168, -79.39769, "LEVEL"))
        self.assertEqual(sauzal.ultima, _peru(2026, 12, 18, 18))
        self.assertEqual(sauzal.ultima.utcoffset(), timedelta(hours=-5))
        self.assertEqual((por["231101"].nombre, por["231101"].nivel_alerta), ("PUERTO INCA", "amarillo"))
        self.assertEqual(por["250101"].nivel_alerta, "amarillo")
        self.assertEqual(por["230717"].nombre, "HUERTAS")             # viene 'HUERTAS ' con espacio
        self.assertEqual(por["117060"].ultima, _peru(2026, 11, 30, 18))   # una estación que no lee hace semanas
        self.assertEqual(por["47E01126"].codigo, "47E01126")          # automática: código hexadecimal
        self.assertNotIn("240103", por)                                 # TAMSHIYACU solo está en el reporte

    def test_hora_de_peru(self):
        [e] = [e for e in fuente.parse_estaciones(ESTACIONES, AHORA)[0] if e.codigo == "214800"]
        self.assertEqual(e.ultima.astimezone(timezone.utc), datetime(2026, 12, 19, 0, 0, tzinfo=timezone.utc))

    def test_descarta_lo_mal_formado_con_aviso(self):
        cuerpo = _lista({
            "105136": {"code": "10-51"},                                  # código raro
            "220213": {"latitude": 10.5},                                 # fuera del Perú
            "214800": {"latitude": None},                                 # sin coordenadas
            "47E01126": {"name": "  "},                                   # sin nombre
            "231101": {"lastDate": "ayer"},                               # ilegible: queda sin lectura
            "250101": {"lastDate": "2026-12-19T03:00:00"},               # más de 1 h en el futuro
            "230717": {"variableOption": "RAIN"},                         # variable desconocida
        })
        estaciones, avisos = fuente.parse_estaciones(cuerpo, AHORA)
        self.assertEqual(len(estaciones), 140)
        por = {e.codigo: e for e in estaciones}
        self.assertIsNone(por["231101"].ultima)
        self.assertIsNone(por["250101"].ultima)
        self.assertEqual(por["250101"].nivel_alerta, "amarillo")        # el nivel igual se guarda
        self.assertIsNone(por["230717"].variable)
        texto = "\n".join(avisos)
        for parte in ("código inesperado ('10-51')", "220213 (MASHCÓN): sin coordenadas en el Perú",
                      "214800 (TICAPAMPA): sin coordenadas", "47E01126: sin nombre",
                      "231101 (PUERTO INCA): lastDate ilegible", "250101 (REQUENA): lastDate en el futuro",
                      "variableOption desconocida ('RAIN')"):
            self.assertIn(parte, texto)

    def test_codigo_repetido_queda_el_mas_reciente(self):
        datos = _datos(ESTACIONES)
        copia = {**datos[0], "lastDate": "2026-12-18T19:00:00", "alertLevel": "RED"}
        vieja = {**datos[0], "lastDate": "2026-12-18T05:00:00"}
        estaciones, avisos = fuente.parse_estaciones(_sobre(datos + [copia, vieja]), AHORA)
        self.assertEqual(len(estaciones), 144)
        [e] = [e for e in estaciones if e.codigo == datos[0]["code"]]
        self.assertEqual((e.ultima, e.nivel_alerta), (_peru(2026, 12, 18, 19), "rojo"))
        self.assertEqual(sum("repetida" in a for a in avisos), 2)

    def test_rechaza_los_cambios_de_forma(self):
        # un vocabulario nuevo en más de la cuarta parte de la lista (37 de 144) tumba la lista entera
        en_espanol = {c: {"alertLevel": "VERDE"} for c in CODIGOS_LISTA[:37]}
        casos = {
            b"<html>Mantenimiento</html>": "no es JSON",
            b'{"data": []}': "forma {status, data}",
            _sobre({"items": []}): "data no es una lista",
            _sobre(_datos(ESTACIONES)[:50]): "solo 50 estaciones válidas de 50",
            _lista(en_espanol): "alertLevel desconocido en 37 de 144 estaciones ('VERDE'",
        }
        for cuerpo, mensaje in casos.items():
            with self.subTest(mensaje=mensaje), self.assertRaises(ValueError) as ctx:
                fuente.parse_estaciones(cuerpo, AHORA)
            self.assertIn(mensaje, str(ctx.exception))
            self.assertNotIsInstance(ctx.exception, fuente.Rechazo)

    def test_un_nivel_desconocido_deja_esa_estacion_sin_nivel(self):
        # una estación (o unas pocas: 36 de 144 todavía) con un nivel nuevo no tumba la lista: queda sin
        # nivel, con su aviso y el valor crudo (la tarea lo marca como falla 'nivel')
        cambios = {c: {"alertLevel": "VERDE"} for c in CODIGOS_LISTA[1:36]}
        cambios["105136"] = {"alertLevel": "PURPLE"}
        estaciones, avisos = fuente.parse_estaciones(_lista(cambios), AHORA)
        self.assertEqual(len(estaciones), 144)
        por = {e.codigo: e for e in estaciones}
        self.assertEqual((por["105136"].nivel_alerta, por["105136"].nivel_desconocido), (None, "PURPLE"))
        self.assertEqual(sum(e.nivel_desconocido is not None for e in estaciones), 36)
        self.assertIn("105136 (SAUZAL): alertLevel desconocido ('PURPLE'); queda sin nivel", avisos)
        self.assertEqual(por["231101"].nivel_alerta, "amarillo")         # las demás, como siempre

    def test_status_false_es_rechazo_con_su_motivo(self):
        with self.assertRaises(fuente.Rechazo) as ctx:
            fuente.parse_estaciones(ERROR, AHORA)
        self.assertIn("La solicitud tiene campos inválidos", str(ctx.exception))
        self.assertIn("time: El campo es obligatorio", str(ctx.exception))

    def test_alertlevel_null_o_vacio_queda_sin_nivel_y_sin_aviso(self):
        estaciones, avisos = fuente.parse_estaciones(
            _lista({"105136": {"alertLevel": None}, "106138": {"alertLevel": "  "}}), AHORA)
        por = {e.codigo: e for e in estaciones}
        for codigo in ("105136", "106138"):
            self.assertEqual((por[codigo].nivel_alerta, por[codigo].nivel_desconocido), (None, None))
        self.assertEqual(avisos, [])


# ---------------------------------------------------------------------------------------
# Vocabularios
# ---------------------------------------------------------------------------------------
class TestNiveles(unittest.TestCase):
    def test_niveles_de_alerta(self):
        for crudo, nivel in [("NORMAL", "normal"), ("YELLOW", "amarillo"), ("ORANGE", "naranja"), ("RED", "rojo"),
                             (" red ", "rojo"), (None, None), ("", None), ("  ", None)]:
            self.assertEqual(fuente.nivel_alerta(crudo), nivel, crudo)
        with self.assertRaises(ValueError):
            fuente.nivel_alerta("PURPLE")

    def test_mismo_vocabulario_que_los_avisos_de_senamhi(self):
        # 2 amarillo, 3 naranja, 4 rojo: los mismos niveles que aviso_senamhi y aviso_hidrologico
        self.assertEqual({k: v for k, v in fuente.NIVEL_ALERTA.items() if v}, {"YELLOW": 2, "ORANGE": 3, "RED": 4})
        self.assertEqual(fuente.NIVELES, ("normal", *(senamhi_avisos.NIVEL_COLOR[n] for n in (2, 3, 4))))

    def test_tendencias(self):
        for crudo, texto in [("A", "ascenso"), ("LA", "ligero_ascenso"), ("E", "estable"),
                             ("LD", "ligero_descenso"), ("D", "descenso"), (" ld ", "ligero_descenso"),
                             ("X", None), (None, None), (3, None)]:
            self.assertEqual(fuente.tendencia(crudo), texto, crudo)


class TestNombreRio(unittest.TestCase):
    def test_estilo_de_ana(self):
        casos = {
            "RÍO TUMBES": "Tumbes",
            "RÍO CHANCAY LAMBAYEQUE": "Chancay Lambayeque",
            "RÍO CHANCAY-HUARAL": "Chancay Huaral",
            "RÍO MARAÑÓN": "Marañón",
            "RÍO MASHCÓN": "Mashcón",
            "RÍO MADRE DE DIOS": "Madre de Dios",
            "RÍO EL INGENIO": "El Ingenio",
            "RÍO LA LECHE": "La Leche",
            "RIO SANTA": "Santa",
            "río  rímac ": "Rímac",
            "RI\u0301O SANTA": "Santa",                       # tilde combinada (NFD)
            "LAGO TITICACA": "Titicaca",                      # como ANA (la web lo reconoce como lago)
            "QUEBRADA SAN FRANCISCO": "San Francisco",
            "TRASVASE RIO MAURE-SAMA-LOCUMBA": "Trasvase Río Maure-Sama-Locumba",
            "TRASVASE DEL RÍO CHOTANO": "Trasvase del Río Chotano",
            "RÍO MAURE": "Maure",                              # ANA: Mauri (no se corrige)
            "Riobamba": "Riobamba",
            "": None, "   ": None, None: None,
        }
        for crudo, nombre in casos.items():
            self.assertEqual(fuente.nombre_rio(crudo), nombre, crudo)

    def test_igual_que_ana_en_los_rios_de_la_web(self):
        # La web empareja por río sin tildes ni mayúsculas (frontend/src/lib/cauces.js). Los ríos del
        # reporte que también tienen trazo de ANA (backend/data/cauces) deben coincidir, salvo los que
        # se escriben distinto en las dos fuentes.
        def sin_tildes(texto):
            import unicodedata
            return unicodedata.normalize("NFD", texto).encode("ascii", "ignore").decode().lower().strip()

        ana = {}
        for archivo in (RAIZ / "backend" / "data" / "cauces").glob("*.geojson"):
            g = json.loads(archivo.read_text(encoding="utf-8"))
            ana[g["rio_ana"]] = g["rio"]
        reporte, _ = fuente.parse_reporte(REPORTE_19, D18, 19)
        comunes = 0
        for f in reporte.filas:
            if f.rio is None:
                continue
            clave = re.sub(r"[^a-z0-9]+", "_", sin_tildes(f.rio)).strip("_")
            if clave in ana:
                comunes += 1
                self.assertEqual(sin_tildes(f.rio), sin_tildes(ana[clave]), f.rio_crudo)
        self.assertGreaterEqual(comunes, 60)
        for propio, de_ana in (("Maure", "mauri"), ("Callacame", "callaccame"), ("Quilviri", "quilvire")):
            self.assertIn(de_ana, ana)
            self.assertIn(propio, {f.rio for f in reporte.filas})

    def test_alias_de_senamhi_como_lo_escribe_ana(self):
        # el mapa 'senamhi' de backend/data/rios/cauces_alias.json (el de cargar_cauces), con el nombre de
        # la copia del cauce de ANA: así la web los empareja por nombre
        self.assertEqual(tarea.alias_rios(), {"biavo": "Biabo", "cajamarquino": "Cajamarca", "callacame": "Callaccame",
                                              "maure": "Mauri", "quilviri": "Quilvire"})
        for propio, de_ana in (("Biavo", "Biabo"), ("Cajamarquino", "Cajamarca"), ("Maure", "Mauri"),
                               ("Callacame", "Callaccame"), ("Quilviri", "Quilvire"), ("Tumbes", "Tumbes"),
                               ("Marañón", "Marañón"), (None, None)):
            self.assertEqual(tarea.rio_como_ana(propio), de_ana, propio)


# ---------------------------------------------------------------------------------------
# Reporte diario
# ---------------------------------------------------------------------------------------
class TestReporte(unittest.TestCase):
    def test_muestra_real_de_las_19(self):
        reporte, avisos = fuente.parse_reporte(REPORTE_19, D18, 19)
        self.assertEqual(avisos, [])
        self.assertEqual((len(reporte.filas), reporte.con_valor), (76, 74))
        self.assertEqual((reporte.etiqueta, reporte.momento), ("2026-12-18 19:00", _peru(2026, 12, 18, 19)))
        por = {f.codigo: f for f in reporte.filas}
        inca = por["231101"]
        self.assertEqual((inca.rio, inca.rio_crudo, inca.cuenca, inca.departamento, inca.sector),
                         ("Pachitea", "RÍO PACHITEA", "Cuenca Pachitea", "HUANUCO", "CENTRO"))
        self.assertEqual((inca.valor, inca.unidad, inca.umbral_rojo, inca.anomalia_pct, inca.tendencia),
                         (4221.1148, "m3/s", 5109.0, 47.9359, "estable"))
        requena = por["250101"]   # nivel en m s. n. m.: la anomalía no es % y no se guarda
        self.assertEqual((requena.valor, requena.unidad, requena.anomalia_pct, requena.tendencia, requena.rio),
                         (128.412, "m.s.n.m", None, "ligero_ascenso", "Ucayali"))
        self.assertEqual(por["47256412"].rio, "Titicaca")
        self.assertIsNone(por["214800"].tendencia)            # TICAPAMPA viene sin tendencia
        self.assertIsNone(por["47E0C74E"].umbral_rojo)        # PTE. INT. MACARA: umbral -999
        self.assertIsNone(por["472191AC"].anomalia_pct)       # SOCSI: anomalía -999
        self.assertIsNone(por["117060"].valor)                # CHUAPALCA: -999 (no lee desde noviembre)
        self.assertEqual(por["117060"].unidad, "m3/s")
        self.assertEqual(Counter(f.unidad for f in reporte.filas), {"m3/s": 63, "m": 10, "m.s.n.m": 3})
        self.assertEqual(Counter(f.tendencia for f in reporte.filas),
                         {"estable": 47, "descenso": 12, "ligero_descenso": 8, None: 6, "ligero_ascenso": 2,
                          "ascenso": 1})

    def test_de_madrugada_las_convencionales_vienen_en_menos_999(self):
        reporte, _ = fuente.parse_reporte(REPORTE_00, D18, 0)
        self.assertEqual((len(reporte.filas), reporte.con_valor), (76, 34))
        cabo_inga = next(f for f in reporte.filas if f.codigo == "47E01126")   # lee a las 06:00
        self.assertEqual((cabo_inga.valor, cabo_inga.rio), (None, "Tumbes"))

    def test_un_dia_sin_lecturas_viene_vacio(self):
        reporte, _ = fuente.parse_reporte(REPORTE_VACIO, date(2026, 12, 20), 10)
        self.assertEqual((len(reporte.filas), reporte.con_valor), (76, 0))
        self.assertTrue(all(f.rio for f in reporte.filas))      # igual trae el río de cada estación

    def test_valores_raros_no_se_usan(self):
        cuerpo = _reporte({
            "231101": {"unit": "l/s"},                      # unidad desconocida
            "47E01126": {"value": -5.0},                     # caudal negativo
            "250101": {"value": "128,4"},                    # no numérico
            "214800": {"value": True},                       # booleano
            "220213": {"trend": "SUBE"},                     # tendencia desconocida
        })
        reporte, avisos = fuente.parse_reporte(cuerpo, D18, 19)
        por = {f.codigo: f for f in reporte.filas}
        self.assertEqual((por["231101"].valor, por["231101"].unidad), (None, None))
        self.assertIsNone(por["47E01126"].valor)
        self.assertIsNone(por["250101"].valor)
        self.assertIsNone(por["214800"].valor)
        self.assertEqual((por["220213"].valor, por["220213"].tendencia), (2.3151, None))
        texto = "\n".join(avisos)
        for parte in ("231101 (PUERTO INCA): unidad desconocida ('l/s')", "47E01126 (CABO INGA): caudal negativo",
                      "250101 (REQUENA): value no numérico ('128,4')", "214800 (TICAPAMPA): value no numérico (True)",
                      "220213 (MASHCÓN): tendencia desconocida ('SUBE')"):
            self.assertIn(parte, texto)

    def test_nan_es_sin_dato(self):
        cuerpo = REPORTE_19.replace(b'"value":2.3151', b'"value":NaN', 1)
        self.assertNotEqual(cuerpo, REPORTE_19)
        reporte, _ = fuente.parse_reporte(cuerpo, D18, 19)
        self.assertIsNone(next(f for f in reporte.filas if f.codigo == "220213").valor)

    def test_rechaza_los_cambios_de_forma(self):
        with self.assertRaisesRegex(ValueError, "data no es una lista"):
            fuente.parse_reporte(_sobre({"rows": []}), D18, 19)
        todas_texto = _sobre([{**r, "value": str(r["value"])} for r in _datos(REPORTE_19)])
        with self.assertRaisesRegex(ValueError, "ninguna fila trae value numérico"):
            fuente.parse_reporte(todas_texto, D18, 19)
        with self.assertRaisesRegex(fuente.Rechazo, "time: El campo es obligatorio"):
            fuente.parse_reporte(ERROR, D18, 19)

    def test_pocas_filas_dejan_aviso(self):
        reporte, avisos = fuente.parse_reporte(_sobre(_datos(REPORTE_19)[:10]), D18, 19)
        self.assertEqual(len(reporte.filas), 10)
        self.assertEqual(avisos, ["el reporte de 2026-12-18 19:00 trae solo 10 filas válidas (suele traer 76)"])


class TestDetalleYResumen(unittest.TestCase):
    def test_detalles_reales(self):
        d = fuente.parse_detalle(DETALLE_SAUZAL, "105136")
        self.assertEqual((d.nombre, d.tipo_cuerpo, d.rio_crudo, d.rio, d.sector, d.lat, d.lon),
                         ("SAUZAL", "RÍO", "RÍO HUANCABAMBA", "Huancabamba", "NORTE", -5.77168, -79.39769))
        self.assertEqual(fuente.parse_detalle(DETALLE_CABO_INGA, "47E01126").rio, "Tumbes")

    def test_detalle_de_otra_estacion_o_inexistente(self):
        with self.assertRaisesRegex(ValueError, "es de la estación '105136'"):
            fuente.parse_detalle(DETALLE_SAUZAL, "220213")
        with self.assertRaisesRegex(fuente.Rechazo, "No existe una estación hidrológica"):
            fuente.parse_detalle(INEXISTENTE, "ZZ999999")
        with self.assertRaisesRegex(ValueError, "data no es un objeto"):
            fuente.parse_detalle(_sobre([]), "105136")

    def test_resumen_real(self):
        r = fuente.parse_resumen(RESUMEN)
        self.assertEqual((r.total, r.sobre_umbral, r.actualizado), (144, 2, _peru(2026, 12, 18, 19)))
        self.assertEqual(r.niveles, {"normal": 142, "amarillo": 2, "naranja": 0, "rojo": 0})

    def test_resumen_con_otra_forma(self):
        with self.assertRaisesRegex(ValueError, "faltan total o levels"):
            fuente.parse_resumen(_sobre({"total": 144}))
        malo = _sobre({**_datos(RESUMEN), "levels": [{"level": "BLUE", "count": 1}]})
        with self.assertRaisesRegex(ValueError, "alertLevel desconocido"):
            fuente.parse_resumen(malo)


# ---------------------------------------------------------------------------------------
# Horas y reportes que hacen falta
# ---------------------------------------------------------------------------------------
class TestHoras(unittest.TestCase):
    def test_hora_en_curso_de_peru(self):
        self.assertEqual(fuente.hora_en_curso(AHORA), (D18, 19))
        self.assertEqual(fuente.hora_en_curso(datetime(2026, 12, 18, 5, 10, tzinfo=timezone.utc)), (D18, 0))
        self.assertEqual(fuente.hora_en_curso(datetime(2026, 12, 18, 4, 59, tzinfo=timezone.utc)), (D17, 23))
        with self.assertRaises(ValueError):
            fuente.hora_en_curso(datetime(2026, 12, 18, 19, 29))   # sin zona horaria

    def test_hora_anterior(self):
        self.assertEqual(fuente.hora_anterior(D18, 19), (D18, 18))
        self.assertEqual(fuente.hora_anterior(D18, 0), (D17, 23))
        self.assertEqual(fuente.hora_anterior(date(2027, 1, 1), 0), (date(2026, 12, 31), 23))

    def test_reportes_a_pedir(self):
        # de 00:00 a 02:59 (Lima) también el de las 23:00 de ayer; desde las 03:00, solo el de la hora
        utc = lambda d, h, m=10: datetime(2026, 12, d, h, m, tzinfo=timezone.utc)   # noqa: E731
        self.assertEqual(fuente.reportes_a_pedir(utc(18, 5)), [(D18, 0), (D17, 23)])
        self.assertEqual(fuente.reportes_a_pedir(utc(18, 7, 59)), [(D18, 2), (D17, 23)])
        self.assertEqual(fuente.reportes_a_pedir(utc(18, 8, 0)), [(D18, 3)])
        self.assertEqual(fuente.reportes_a_pedir(AHORA), [(D18, 19)])
        self.assertEqual(fuente.reportes_a_pedir(utc(18, 4, 59)), [(D17, 23)])     # 23:59 del 17
        self.assertEqual(fuente.reportes_a_pedir(datetime(2027, 1, 1, 6, 0, tzinfo=timezone.utc)),
                         [(date(2027, 1, 1), 1), (date(2026, 12, 31), 23)])

    def test_fechas_de_la_api(self):
        p = fuente.parse_fecha_hora
        self.assertEqual(p("2026-12-18T18:00:00"), _peru(2026, 12, 18, 18))      # sin zona: hora de Perú
        self.assertEqual(p("2026-12-18T23:00:00Z"), _peru(2026, 12, 18, 18))     # con zona: se convierte
        self.assertEqual(p("2026-12-18T18:00:00-05:00"), _peru(2026, 12, 18, 18))
        self.assertEqual(p("2026-12-18T18:00"), _peru(2026, 12, 18, 18))
        for malo in ("2026-02-30T10:00:00", "18/12/2026 18:00", "", None, 1734567890):
            self.assertIsNone(p(malo), malo)

    def test_url_del_reporte_con_la_hora_literal(self):
        self.assertEqual(fuente.url_reporte(D18, 7),
                         "https://servicios.senamhi.gob.pe/api/hydrology/reports/daily?date=2026-12-18&time=07:00")
        self.assertEqual(fuente.url_estaciones(),
                         "https://servicios.senamhi.gob.pe/api/hydrology/stations?product=MONITORING")


# ---------------------------------------------------------------------------------------
# Unión de la lista y los reportes
# ---------------------------------------------------------------------------------------
class TestUnir(unittest.TestCase):
    def setUp(self):
        self.estaciones, _ = fuente.parse_estaciones(ESTACIONES, AHORA)
        self.reporte, _ = fuente.parse_reporte(REPORTE_19, D18, 19)

    def test_muestra_real(self):
        lecturas, conteo = fuente.unir(self.estaciones, [self.reporte])
        self.assertEqual(len(lecturas), 144)
        self.assertEqual(conteo, {"con_valor": 74, "sin_hora": 0, "sin_reporte": 69, "sin_lectura": 0,
                                  "solo_en_reporte": ["240103"]})
        por = {lec.codigo: lec for lec in lecturas}
        self.assertEqual(por["214800"], fuente.Lectura(
            codigo="214800", fecha_hora=_peru(2026, 12, 18, 19), valor=2.3256, unidad="m3/s", umbral_rojo=40.0,
            tendencia=None, anomalia_pct=-10.2605, nivel_alerta="normal"))
        inca = por["231101"]   # leyó a las 10:00: el reporte de las 19:00 trae ese valor
        self.assertEqual((inca.fecha_hora, inca.valor, inca.nivel_alerta),
                         (_peru(2026, 12, 18, 10), 4221.1148, "amarillo"))
        sauzal = por["105136"]   # no está en el reporte: solo su nivel de alerta
        self.assertEqual((sauzal.fecha_hora, sauzal.valor, sauzal.unidad, sauzal.nivel_alerta),
                         (_peru(2026, 12, 18, 18), None, None, "normal"))
        self.assertIsNone(por["117060"].valor)   # CHUAPALCA: lastDate del 30-11 y -999

    def test_solo_fecha_lo_que_puede(self):
        cuerpo = _lista({
            "214800": {"lastDate": "2026-12-18T20:00:00"},   # más nueva que el reporte (19:00)
            "47E01126": {"lastDate": "2026-12-17T06:00:00"},  # de ayer: el reporte de hoy no es su reporte
            "220213": {"lastDate": "2026-12-18T19:00:00"},    # justo la hora del reporte: vale
        })
        estaciones, _ = fuente.parse_estaciones(cuerpo, AHORA)
        lecturas, conteo = fuente.unir(estaciones, [self.reporte])
        por = {lec.codigo: lec for lec in lecturas}
        self.assertEqual(conteo["sin_hora"], 1)                       # solo la de las 20:00
        self.assertEqual(conteo["con_valor"], 72)
        self.assertEqual((por["214800"].fecha_hora, por["214800"].valor, por["214800"].unidad),
                         (_peru(2026, 12, 18, 20), None, None))
        self.assertEqual((por["47E01126"].valor, por["47E01126"].nivel_alerta), (None, "normal"))
        self.assertEqual(por["220213"].valor, 2.3151)

    def test_cada_estacion_con_el_reporte_de_su_dia(self):
        # A las 00:10: las que ya leyeron a las 00:00 salen del reporte de hoy, las que siguen en las 22:00
        # o 23:00 de ayer, del de las 23:00 de ayer (aquí, el contenido de la muestra de las 19:00)
        estaciones, _ = fuente.parse_estaciones(_lista_de_medianoche(), MEDIANOCHE)
        hoy, _ = fuente.parse_reporte(REPORTE_00, D18, 0)
        ayer, _ = fuente.parse_reporte(REPORTE_19, D17, 23)
        lecturas, conteo = fuente.unir(estaciones, [hoy, ayer])
        por = {lec.codigo: lec for lec in lecturas}
        self.assertEqual((conteo["con_valor"], conteo["sin_hora"], conteo["sin_reporte"]), (74, 0, 69))
        self.assertEqual((por["214800"].fecha_hora, por["214800"].valor),                # leyó a las 00:00
                         (_peru(2026, 12, 18, 0), next(f.valor for f in hoy.filas if f.codigo == "214800")))
        self.assertEqual((por["231101"].fecha_hora, por["231101"].valor), (_peru(2026, 12, 17, 22), 4221.1148))
        # solo con el de hoy (lo que hacía la versión anterior), las de ayer quedan sin valor y sin aviso
        _, solo_hoy = fuente.unir(estaciones, [hoy])
        self.assertEqual((solo_hoy["con_valor"], solo_hoy["sin_hora"]), (34, 0))

    def test_de_dos_reportes_del_mismo_dia_vale_el_mas_tardio(self):
        de_las_00, _ = fuente.parse_reporte(REPORTE_00, D18, 0)
        for orden in ([self.reporte, de_las_00], [de_las_00, self.reporte, None]):
            lecturas, conteo = fuente.unir(self.estaciones, orden)
            self.assertEqual(conteo["con_valor"], 74)
            self.assertEqual(next(lec for lec in lecturas if lec.codigo == "231101").valor, 4221.1148)

    def test_sin_reporte_solo_niveles(self):
        for sin in ([], [None]):
            lecturas, conteo = fuente.unir(self.estaciones, sin)
            self.assertEqual(len(lecturas), 144)
            self.assertTrue(all(lec.valor is None and lec.nivel_alerta for lec in lecturas))
            self.assertEqual((conteo["con_valor"], conteo["sin_reporte"], conteo["solo_en_reporte"]), (0, 144, []))

    def test_sin_lastdate_no_hay_lectura(self):
        estaciones, _ = fuente.parse_estaciones(_lista({"105136": {"lastDate": None}}), AHORA)
        lecturas, conteo = fuente.unir(estaciones, [self.reporte])
        self.assertEqual((len(lecturas), conteo["sin_lectura"]), (143, 1))


# ---------------------------------------------------------------------------------------
# Red simulada (se reemplaza _http.get_bytes: se prueban también los reintentos y los topes)
# ---------------------------------------------------------------------------------------
class _Red:
    """Responde por URL como la API y anota cada pedido (url, max_bytes)."""

    def __init__(self, lista=ESTACIONES, reportes=None, resumen=RESUMEN, detalles=None,
                 capa=urllib.error.URLError(TimeoutError("timed out"))):
        self.lista, self.resumen, self.capa = lista, resumen, capa   # capa: la del respaldo (caída por defecto)
        self.reportes = {("2026-12-18", "19:00"): REPORTE_19} if reportes is None else reportes
        self.detalles = detalles or {}          # codigo -> bytes | excepción (por defecto, _detalle)
        self.pedidos: list[tuple[str, int]] = []

    def __call__(self, url, max_bytes=None):
        self.pedidos.append((url, max_bytes))
        base, _, consulta = url.partition("?")
        if base == fuente.URL_ESTACIONES:
            self._sin_tope(max_bytes, fuente.MAX_LISTA_BYTES)
            return self._dar(self.lista)
        if base == fuente.URL_REPORTE:
            self._sin_tope(max_bytes, fuente.MAX_LISTA_BYTES)
            q = urllib.parse.parse_qs(consulta)
            return self._dar(self.reportes[(q["date"][0], q["time"][0])])
        if base == fuente.URL_RESUMEN:
            self._sin_tope(max_bytes, fuente.MAX_CHICO_BYTES)
            return self._dar(self.resumen)
        if url == fuente.url_capa(fuente.CAPA_ESTACIONES):
            self._sin_tope(max_bytes, fuente.MAX_CAPA_BYTES)
            return self._dar(self.capa)
        prefijo = fuente.URL_DETALLE.format(codigo="")
        if base.startswith(prefijo):
            self._sin_tope(max_bytes, fuente.MAX_CHICO_BYTES)
            codigo = base[len(prefijo):]
            return self._dar(self.detalles.get(codigo, _detalle(codigo)))
        raise AssertionError(f"URL inesperada: {url}")

    @staticmethod
    def _sin_tope(max_bytes, esperado):
        assert max_bytes == esperado, (max_bytes, esperado)

    @staticmethod
    def _dar(respuesta):
        if isinstance(respuesta, BaseException):
            raise respuesta
        return respuesta

    def urls(self, recurso):
        base = {"lista": fuente.URL_ESTACIONES, "reporte": fuente.URL_REPORTE, "resumen": fuente.URL_RESUMEN,
                "detalle": fuente.URL_DETALLE.format(codigo=""), "capa": fuente.GEOSERVER}[recurso]
        return [u for u, _ in self.pedidos if u.partition("?")[0].startswith(base)
                and (recurso != "lista" or u.partition("?")[0] == base)]


@contextmanager
def _red_simulada(red):
    with mock.patch.object(_http, "get_bytes", red), mock.patch.object(_http.time, "sleep") as espera:
        yield espera


class _SinLogs(unittest.TestCase):
    def setUp(self):
        logging.disable(logging.WARNING)   # _http avisa de cada reintento simulado
        self.addCleanup(logging.disable, logging.NOTSET)


class TestReporteHttp(_SinLogs):
    def test_un_pedido_con_la_hora_literal(self):
        red = _Red()
        with _red_simulada(red):
            reporte, avisos = fuente.reporte(D18, 19)
        self.assertEqual((reporte.etiqueta, reporte.con_valor, avisos), ("2026-12-18 19:00", 74, []))
        self.assertEqual(red.pedidos, [(fuente.url_reporte(D18, 19), fuente.MAX_LISTA_BYTES)])

    def test_5xx_se_reintenta(self):
        url = fuente.url_reporte(D18, 18)
        red = _Red(reportes={("2026-12-18", "18:00"): _http_error(url, 503)})
        with _red_simulada(red) as espera, self.assertRaises(urllib.error.HTTPError):
            fuente.reporte(D18, 18)
        self.assertEqual(len(red.urls("reporte")), _http.INTENTOS)
        self.assertEqual([c.args for c in espera.call_args_list], [(2,), (4,)])

    def test_sin_respuesta_sale_la_excepcion(self):
        red = _Red(reportes={("2026-12-18", "19:00"): urllib.error.URLError(TimeoutError("timed out"))})
        with _red_simulada(red), self.assertRaises(urllib.error.URLError):
            fuente.reporte(D18, 19)
        self.assertEqual(len(red.pedidos), _http.INTENTOS)

    def test_tope_de_tamano(self):
        def demasiado(url, max_bytes=None):
            raise ValueError(f"La descarga supera el limite de {max_bytes} bytes")
        with mock.patch.object(_http, "get_bytes", demasiado), self.assertRaisesRegex(ValueError, "2097152"):
            fuente.estaciones(AHORA)


class TestDetalleHttp(_SinLogs):
    URL = fuente.URL_DETALLE.format(codigo="ZZ999999")

    def pedir(self, respuesta, codigo="ZZ999999"):
        red = _Red(detalles={codigo: respuesta})
        with _red_simulada(red):
            try:
                return fuente.detalle(codigo), red
            except Exception as e:
                self.error = e
                return None, red

    def test_lee_el_detalle(self):
        d, red = self.pedir(DETALLE_SAUZAL, "105136")
        self.assertEqual(d.rio, "Huancabamba")
        self.assertEqual(red.pedidos, [(f"{fuente.API}/hydrology/stations/105136", fuente.MAX_CHICO_BYTES)])

    def test_404_de_la_api_es_rechazo_sin_reintentos(self):
        _, red = self.pedir(_http_error(self.URL, 404, INEXISTENTE))
        self.assertIsInstance(self.error, fuente.Rechazo)
        self.assertEqual(str(self.error), "SENAMHI estación ZZ999999: HTTP 404 (No existe una estación "
                                          "hidrológica con el código ZZ999999)")
        self.assertEqual(len(red.pedidos), 1)

    def test_400_con_status_false_es_rechazo(self):
        cuerpo = json.dumps({"status": False, "message": "La solicitud tiene campos inválidos", "data": None,
                             "validations": [{"field": "code", "message": "inválido"}]}).encode()
        self.pedir(_http_error(self.URL, 400, cuerpo))
        self.assertIsInstance(self.error, fuente.Rechazo)

    def test_otros_4xx_no_son_rechazo(self):
        # 403 (un WAF), 408, 429 (límite de pedidos) o un 404 que no viene de la API (HTML de un proxy, una
        # ruta que cambió): no dicen que la estación no exista; marcarla la dejaría 30 días sin pedir
        casos = [(403, INEXISTENTE), (408, b""), (429, b'{"status": false, "message": "Too Many Requests"}'),
                 (404, b"<html><body>Not Found</body></html>"), (404, b""), (410, b'{"message": "gone"}')]
        for codigo, cuerpo in casos:
            with self.subTest(codigo=codigo, cuerpo=cuerpo[:20]):
                _, red = self.pedir(_http_error(self.URL, codigo, cuerpo))
                self.assertIsInstance(self.error, urllib.error.HTTPError)
                self.assertNotIsInstance(self.error, fuente.Rechazo)
                self.assertEqual(self.error.code, codigo)
                self.assertEqual(len(red.pedidos), 1)      # _http no reintenta los 4xx

    def test_5xx_se_reintenta_y_sale_como_error_de_red(self):
        _, red = self.pedir(_http_error(fuente.URL_DETALLE.format(codigo="105136"), 502), "105136")
        self.assertIsInstance(self.error, urllib.error.HTTPError)
        self.assertNotIsInstance(self.error, fuente.Rechazo)
        self.assertEqual(len(red.pedidos), _http.INTENTOS)

    def test_codigo_raro_no_se_pide(self):
        red = _Red()
        with _red_simulada(red), self.assertRaises(ValueError):
            fuente.detalle("../stations")
        self.assertEqual(red.pedidos, [])


# ---------------------------------------------------------------------------------------
# Tarea 'hidrometria' con la red y la BD simuladas
# ---------------------------------------------------------------------------------------
INICIO = "-- conectar()"   # marca de cada conexión abierta en el registro

CLAVES_RESUMEN = {"via", "estaciones", "en_reporte", "con_valor", "sin_hora", "sobre_umbral", "alertas", "reporte",
                  "reporte_anterior", "hora", "con_rio", "sin_rio", "sin_departamento", "detalles",
                  "solo_en_reporte", "viejas", "nivel_desconocido", "sueltas", "escritas", "purgadas", "atribucion",
                  "fallas", "avisos"}


class _Cursor:
    def __init__(self, conn):
        self.conn, self.ultima, self.rowcount = conn, None, -1

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False

    def execute(self, sql, params=None):
        self.conn.registro.append((sql, params))
        self.ultima = sql
        self.rowcount = self.conn.purgadas if sql == tarea.SQL_PURGA else 1

    def executemany(self, sql, filas):
        filas = list(filas)
        self.conn.registro.append((sql, filas))
        self.rowcount = len(filas) - self.conn.iguales if sql == tarea.SQL_LECTURA else len(filas)

    def fetchone(self):
        assert self.ultima == tarea.SQL_HAY_TABLAS, self.ultima
        return (self.conn.migrada,)

    def fetchall(self):
        if self.ultima == tarea.SQL_CATALOGO:
            return [(codigo, *guardada) for codigo, guardada in self.conn.catalogo.items()]
        assert self.ultima == tarea.SQL_ESTACIONES_SENAMHI, self.ultima
        return list(self.conn.refs)


class _Conexion:
    """
    Anota cada sentencia. catalogo: {codigo: Guardada} ya guardado en la BD; refs: filas (cod,
    departamento, lat, lon) de la tabla estacion.
    """

    def __init__(self, migrada=True, catalogo=None, refs=(), purgadas=3, iguales=0):
        self.migrada, self.catalogo, self.refs = migrada, catalogo or {}, refs
        self.purgadas, self.iguales = purgadas, iguales
        self.registro: list = []

    def cursor(self):
        return _Cursor(self)

    def params(self, sql):
        return [p for s, p in self.registro if s == sql]

    def sentencias(self):
        return [s for s, _ in self.registro]

    def transaccion_de_escritura(self):
        """Las sentencias de la conexión que tomó el candado."""
        bloques, actual = [], None
        for s in self.sentencias():
            if s == INICIO:
                actual = []
                bloques.append(actual)
            else:
                actual.append(s)
        return [b for b in bloques if tarea.SQL_CANDADO in b]


class _Reloj:
    def __init__(self, paso=0.0):
        self.t, self.paso = 0.0, paso

    def __call__(self):
        actual = self.t
        self.t += self.paso
        return actual


def _ya_guardado(rio_crudo=None, detalle_en=None, departamento=None, lat=None, lon=None) -> tarea.Guardada:
    return tarea.Guardada(rio_crudo, detalle_en, departamento, lat, lon)


def _catalogo_de_la_api(**por_codigo) -> dict:
    """El catálogo que dejó la API (las 144 de la muestra con su coordenada); por_codigo: Guardada distintas."""
    estaciones, _ = fuente.parse_estaciones(ESTACIONES)
    return {e.codigo: por_codigo.get(e.codigo) or _ya_guardado(lat=e.lat, lon=e.lon) for e in estaciones}


class _ConTarea(unittest.TestCase):
    """La tarea con la red y la BD simuladas (sin pruebas propias: las usan TestTarea y TestTareaConRespaldo)."""

    def setUp(self):
        logging.disable(logging.ERROR)   # la tarea avisa de las fallas simuladas
        self.addCleanup(logging.disable, logging.NOTSET)

    def correr(self, red=None, conn=None, ahora=AHORA, reloj=None):
        red = red or _Red()
        conn = conn or _Conexion()
        self.pausas = 0

        @contextmanager
        def falso_conectar():
            conn.registro.append((INICIO, None))
            yield conn

        def falsa_pausa():
            self.pausas += 1

        self.excepcion = None
        with mock.patch.object(tarea, "conectar", falso_conectar), _red_simulada(red), \
             mock.patch.object(fuente, "pausa", falsa_pausa), mock.patch.object(tarea, "_reloj", reloj or _Reloj()):
            try:
                devuelto = tarea.actualizar(ahora)
            except Exception as e:
                self.excepcion, devuelto = e, None
        [(servicio, datos)] = conn.params(SQL_LATIDO)   # el latido se escribe siempre, una vez
        self.assertEqual(servicio, "hidrometria")
        resumen = json.loads(datos)
        if devuelto is not None:
            self.assertEqual(resumen, devuelto)
        self.assertEqual(set(resumen), CLAVES_RESUMEN)
        self.assertEqual(resumen["atribucion"], senamhi_avisos.ATRIBUCION)
        self.assertEqual(conn.registro[:2], [(INICIO, None), (tarea.SQL_HAY_TABLAS, None)])
        return conn, red, resumen

    def assertEscribio(self, conn):
        """Una sola transacción de escritura, con el candado primero y en este orden."""
        [escritura] = conn.transaccion_de_escritura()
        self.assertEqual(escritura, [tarea.SQL_CANDADO, tarea.SQL_ESTACION, tarea.SQL_LECTURA, tarea.SQL_PURGA,
                                     SQL_LATIDO])
        self.assertEqual(conn.params(tarea.SQL_PURGA), [(tarea.PURGA_DIAS,)])

    @staticmethod
    def lecturas(conn) -> dict:
        [filas] = conn.params(tarea.SQL_LECTURA)
        return {f["codigo"]: f for f in filas}

    @staticmethod
    def catalogo(conn) -> dict:
        [filas] = conn.params(tarea.SQL_ESTACION)
        return {f["codigo"]: f for f in filas}


class TestTarea(_ConTarea):
    def test_sin_la_migracion_no_consulta_nada(self):
        conn, red, resumen = self.correr(conn=_Conexion(migrada=False))
        self.assertIsInstance(self.excepcion, RuntimeError)
        self.assertIn("aplicar la migración 20261218200000_hidrometria_senamhi", str(self.excepcion))
        self.assertEqual(red.pedidos, [])
        self.assertEqual(conn.sentencias(), [INICIO, tarea.SQL_HAY_TABLAS, INICIO, SQL_LATIDO])
        self.assertEqual((resumen["fallas"], resumen["avisos"]), (["migracion"], [tarea.AVISO_SIN_TABLAS]))
        self.assertIsNone(resumen["estaciones"])
        self.assertEqual(resumen["detalles"], [])

    def test_corrida_normal(self):
        conn, red, resumen = self.correr()
        self.assertIsNone(self.excepcion)
        self.assertEscribio(conn)
        catalogo, lecturas = self.catalogo(conn), self.lecturas(conn)
        self.assertEqual((len(catalogo), len(lecturas)), (144, 144))
        self.assertEqual(list(catalogo), CODIGOS_LISTA)
        self.assertEqual(catalogo["47E01126"], {
            "codigo": "47E01126", "nombre": "CABO INGA", "rio": "Tumbes", "rio_crudo": "RÍO TUMBES",
            "cuenca": "Cuenca Tumbes", "departamento": "Tumbes", "zona": "01", "sector": "NORTE", "variable": "FLOW",
            "lat": catalogo["47E01126"]["lat"], "lon": catalogo["47E01126"]["lon"], "detalle_en": None})
        self.assertEqual((catalogo["231101"]["departamento"], catalogo["220213"]["rio"], catalogo["220213"]["cuenca"]),
                         ("Huánuco", "Mashcón", "Cuenca Crisnejas"))
        # 69 estaciones no están en el reporte: se piden 25 detalles (en orden de código) con pausa
        pedidos = FUERA_DEL_REPORTE[:tarea.MAX_DETALLES]
        self.assertEqual(red.urls("detalle"), [fuente.URL_DETALLE.format(codigo=c) for c in pedidos])
        self.assertEqual(self.pausas, tarea.MAX_DETALLES)
        for c in pedidos:
            self.assertEqual((catalogo[c]["rio"], catalogo[c]["rio_crudo"], catalogo[c]["sector"],
                              catalogo[c]["detalle_en"]), ("Prueba", "RÍO PRUEBA", "CENTRO", AHORA), c)
            self.assertIsNone(catalogo[c]["departamento"])   # sin la tabla estacion: el detalle no lo trae
        self.assertEqual((catalogo[FUERA_DEL_REPORTE[-1]]["rio"], catalogo[FUERA_DEL_REPORTE[-1]]["detalle_en"]),
                         (None, None))
        self.assertEqual(lecturas["214800"], {"codigo": "214800", "fecha_hora": _peru(2026, 12, 18, 19),
                                              "valor": 2.3256, "unidad": "m3/s", "umbral_rojo": 40.0,
                                              "tendencia": None, "anomalia_pct": -10.2605, "nivel_alerta": "normal"})
        self.assertEqual((lecturas["105136"]["valor"], lecturas["105136"]["nivel_alerta"]), (None, "normal"))
        self.assertEqual({k: resumen[k] for k in CLAVES_RESUMEN - {"atribucion", "avisos"}}, {
            "via": "api", "sueltas": [],
            "estaciones": 144, "en_reporte": 76, "con_valor": 74, "sin_hora": 0, "sobre_umbral": 2,
            "alertas": {"amarillo": 2, "naranja": 0, "rojo": 0}, "reporte": "2026-12-18 19:00",
            "reporte_anterior": None, "hora": "2026-12-18T19:00:00-05:00", "con_rio": 100, "sin_rio": 44,
            "sin_departamento": 66, "detalles": sorted(pedidos), "solo_en_reporte": ["240103"], "viejas": [],
            "nivel_desconocido": [], "escritas": 144, "purgadas": 3, "fallas": []})
        # TAMSHIYACU (siempre en el reporte y nunca en la lista) va en solo_en_reporte, sin aviso: una
        # corrida normal (con el catálogo ya completo) no deja ningún aviso
        self.assertEqual(resumen["avisos"], ["detalles: faltan 44 más (máximo 25 por corrida); "
                                             "quedan para la próxima corrida"])
        # una petición por recurso (más los detalles), en este orden: de día, un solo reporte
        self.assertEqual([u for u, _ in red.pedidos][:3],
                         [fuente.url_estaciones(), fuente.url_reporte(D18, 19), fuente.URL_RESUMEN])
        self.assertEqual(red.urls("reporte"), [fuente.url_reporte(D18, 19)])

    def test_con_el_catalogo_completo_no_hay_avisos(self):
        catalogo = {c: _ya_guardado("RÍO X", AHORA - timedelta(days=2), "Lima") for c in FUERA_DEL_REPORTE}
        _, red, resumen = self.correr(conn=_Conexion(catalogo=catalogo))
        self.assertEqual((resumen["avisos"], resumen["fallas"]), ([], []))
        self.assertEqual((resumen["con_rio"], resumen["sin_rio"], resumen["sin_departamento"]), (144, 0, 0))
        self.assertEqual(red.urls("detalle"), [])

    def test_lo_que_no_cambio_no_cuenta_como_escrito(self):
        _, _, resumen = self.correr(conn=_Conexion(iguales=140))
        self.assertEqual(resumen["escritas"], 4)

    def test_el_catalogo_guardado_evita_los_detalles(self):
        hace_un_rato = AHORA - timedelta(days=2)
        catalogo = {c: _ya_guardado("RÍO X", hace_un_rato) for c in FUERA_DEL_REPORTE}
        conn, red, resumen = self.correr(conn=_Conexion(catalogo=catalogo))
        self.assertEqual(red.urls("detalle"), [])
        self.assertEqual((resumen["con_rio"], resumen["sin_rio"], resumen["detalles"]), (144, 0, []))
        # lo que esta corrida no sabe va en None: el upsert conserva lo guardado
        fila = self.catalogo(conn)[FUERA_DEL_REPORTE[0]]
        self.assertEqual((fila["rio"], fila["rio_crudo"], fila["detalle_en"]), (None, None, None))

    def test_un_detalle_sin_rio_se_vuelve_a_pedir_al_mes(self):
        viejo, reciente = FUERA_DEL_REPORTE[0], FUERA_DEL_REPORTE[1]
        catalogo = {c: _ya_guardado("RÍO X") for c in FUERA_DEL_REPORTE}
        catalogo[viejo] = _ya_guardado(None, AHORA - timedelta(days=tarea.REINTENTO_DIAS + 1))
        catalogo[reciente] = _ya_guardado(None, AHORA - timedelta(days=tarea.REINTENTO_DIAS - 1))
        _, red, resumen = self.correr(conn=_Conexion(catalogo=catalogo))
        self.assertEqual(red.urls("detalle"), [fuente.URL_DETALLE.format(codigo=viejo)])
        self.assertEqual((resumen["detalles"], resumen["sin_rio"]), ([viejo], 1))

    def test_primero_las_estaciones_en_alerta(self):
        roja, naranja = FUERA_DEL_REPORTE[-1], FUERA_DEL_REPORTE[-2]
        red = _Red(lista=_lista({roja: {"alertLevel": "RED"}, naranja: {"alertLevel": "ORANGE"}}))
        _, red, resumen = self.correr(red=red)
        self.assertEqual(red.urls("detalle")[:3], [fuente.URL_DETALLE.format(codigo=c)
                                                   for c in (roja, naranja, FUERA_DEL_REPORTE[0])])
        self.assertEqual(resumen["alertas"], {"amarillo": 2, "naranja": 1, "rojo": 1})
        self.assertEqual(resumen["sobre_umbral"], 4)

    def test_detalle_inexistente_se_marca_y_de_red_no(self):
        inexistente, caido = FUERA_DEL_REPORTE[0], FUERA_DEL_REPORTE[1]
        sin_cuerpo, rechazado = FUERA_DEL_REPORTE[2], FUERA_DEL_REPORTE[3]
        red = _Red(detalles={
            inexistente: _http_error(fuente.URL_DETALLE.format(codigo=inexistente), 404, INEXISTENTE),
            caido: urllib.error.URLError(TimeoutError("timed out")),
            sin_cuerpo: _detalle(sin_cuerpo, cuerpo=None),
            rechazado: _http_error(fuente.URL_DETALLE.format(codigo=rechazado), 408, b""),
        })
        conn, red, resumen = self.correr(red=red)
        self.assertIsNone(self.excepcion)               # un detalle caído no tumba la tarea
        # ni es falla: SQL_LATIDO contaría la corrida como fallida (ok_en quieto, fallando_desde puesto)
        self.assertEqual(resumen["fallas"], [])
        por = self.catalogo(conn)
        self.assertEqual(por[inexistente]["detalle_en"], AHORA)   # no se vuelve a pedir en 30 días
        self.assertEqual(por[sin_cuerpo]["detalle_en"], AHORA)
        self.assertIsNone(por[caido]["detalle_en"])                # se vuelve a pedir en la próxima corrida
        self.assertIsNone(por[rechazado]["detalle_en"])            # un 408 no dice que no exista
        self.assertEqual(len(red.urls("detalle")), tarea.MAX_DETALLES + _http.INTENTOS - 1)
        texto = "\n".join(resumen["avisos"])
        self.assertIn(f"detalle {inexistente} (", texto)
        self.assertIn("HTTP 404 (No existe una estación hidrológica", texto)
        self.assertIn(f"detalle {caido} (", texto)
        self.assertIn("se vuelve a pedir en la próxima corrida", texto)
        self.assertIn(f"detalle {sin_cuerpo} (", texto)
        self.assertIn("no da su cuerpo de agua", texto)
        self.assertIn(f"detalle {rechazado} (", texto)
        self.assertNotIn(inexistente, resumen["detalles"])
        self.assertIn(sin_cuerpo, resumen["detalles"])

    def test_429_corta_los_detalles_sin_marcar(self):
        primero = FUERA_DEL_REPORTE[0]
        red = _Red(detalles={primero: _http_error(fuente.URL_DETALLE.format(codigo=primero), 429, b"")})
        conn, red, resumen = self.correr(red=red)
        self.assertIsNone(self.excepcion)
        self.assertEqual(red.urls("detalle"), [fuente.URL_DETALLE.format(codigo=primero)])
        self.assertEqual(resumen["fallas"], [])         # solo el aviso de abajo
        self.assertIsNone(self.catalogo(conn)[primero]["detalle_en"])
        self.assertIn(f"SENAMHI pide parar: este y los {tarea.MAX_DETALLES - 1} que faltaban quedan para la "
                      "próxima corrida", "\n".join(resumen["avisos"]))

    def test_plazo_corta_los_detalles(self):
        # cada lectura del reloj avanza 40 s: inicio 0, resumen 40, detalles a los 80 y 120; a los 160 para
        _, red, resumen = self.correr(reloj=_Reloj(paso=40))
        self.assertEqual(len(red.urls("detalle")), 2)
        self.assertIn("detalles: sin pedir 23 (la tarea ya lleva más de 150 s", "\n".join(resumen["avisos"]))
        self.assertIsNone(self.excepcion)

    def test_plazo_vencido_no_pide_el_resumen(self):
        _, red, resumen = self.correr(reloj=_Reloj(paso=200))
        self.assertEqual((red.urls("resumen"), red.urls("detalle")), ([], []))
        self.assertIn("resumen: no se pidió (la tarea ya lleva más de 150 s)", resumen["avisos"])

    def test_resumen_que_no_cuadra_o_caido_solo_avisa(self):
        otro = _sobre({**_datos(RESUMEN), "total": 150, "overThreshold": 3,
                       "levels": [{"level": "YELLOW", "count": 3}, {"level": "NORMAL", "count": 147}]})
        _, _, resumen = self.correr(red=_Red(resumen=otro))
        self.assertEqual(resumen["fallas"], [])
        texto = "\n".join(resumen["avisos"])
        self.assertIn("resumen: el observatorio cuenta 150 estaciones y la lista trae 144 válidas", texto)
        self.assertIn("amarillo 3 frente a 2", texto)
        self.assertIn("dice 3 estaciones sobre umbral", texto)
        _, _, resumen = self.correr(red=_Red(resumen=_http_error(fuente.URL_RESUMEN, 404)))
        self.assertEqual(resumen["fallas"], [])
        self.assertTrue(any(a.startswith("resumen: HTTPError") for a in resumen["avisos"]))

    def test_lista_caida_solo_deja_el_latido(self):
        # la API y el respaldo caídos: los intentos de la lista, los dos de la capa y solo el latido
        red = _Red(lista=urllib.error.URLError(TimeoutError("timed out")))
        conn, red, resumen = self.correr(red=red, conn=_Conexion(catalogo=_catalogo_de_la_api()))
        self.assertIsInstance(self.excepcion, RuntimeError)
        self.assertIn("no se pudo leer la lista de monitoreo", str(self.excepcion))
        self.assertIn("ni la capa g_dbphisis:estaciones_monitoreo", str(self.excepcion))
        self.assertEqual(len(red.pedidos), _http.INTENTOS + fuente.INTENTOS_CAPA)
        self.assertEqual(red.urls("capa"), [fuente.url_capa(fuente.CAPA_ESTACIONES)] * fuente.INTENTOS_CAPA)
        self.assertEqual(conn.sentencias(), [INICIO, tarea.SQL_HAY_TABLAS, tarea.SQL_CATALOGO,
                                             tarea.SQL_ESTACIONES_SENAMHI, INICIO, SQL_LATIDO])
        self.assertEqual((resumen["fallas"], resumen["via"]), (["estaciones"], None))
        self.assertIsNone(resumen["estaciones"])
        self.assertEqual([a.split(":")[0] for a in resumen["avisos"]], ["lista", "respaldo g_dbphisis"])

    def test_lista_con_otra_forma(self):
        conn, _, resumen = self.correr(red=_Red(lista=_sobre({"estaciones": []})))
        self.assertIsInstance(self.excepcion, RuntimeError)
        self.assertEqual(resumen["fallas"], ["estaciones"])
        self.assertIn("data no es una lista", resumen["avisos"][0])
        self.assertEqual(conn.transaccion_de_escritura(), [])

    def test_nivel_desconocido_es_falla_pero_se_guarda_todo(self):
        red = _Red(lista=_lista({"105136": {"alertLevel": "PURPLE"}}))
        conn, _, resumen = self.correr(red=red)
        self.assertIsInstance(self.excepcion, RuntimeError)          # después del latido: Celery la marca
        self.assertIn("alertLevel desconocido en 105136", str(self.excepcion))
        self.assertEscribio(conn)
        lecturas = self.lecturas(conn)
        self.assertEqual(len(lecturas), 144)
        self.assertIsNone(lecturas["105136"]["nivel_alerta"])
        self.assertEqual(lecturas["231101"]["nivel_alerta"], "amarillo")
        self.assertEqual((resumen["fallas"], resumen["nivel_desconocido"], resumen["con_valor"]),
                         (["nivel"], ["105136"], 74))
        self.assertIn("lista: 105136 (SAUZAL): alertLevel desconocido ('PURPLE'); queda sin nivel", resumen["avisos"])

    def test_reporte_caido_guarda_los_niveles(self):
        url = fuente.url_reporte(D18, 19)
        conn, _, resumen = self.correr(red=_Red(reportes={("2026-12-18", "19:00"): _http_error(url, 500)}))
        self.assertIsInstance(self.excepcion, RuntimeError)           # después del latido
        self.assertIn("el reporte diario no respondió", str(self.excepcion))
        self.assertEscribio(conn)
        lecturas = self.lecturas(conn)
        self.assertEqual(len(lecturas), 144)
        self.assertTrue(all(f["valor"] is None and f["nivel_alerta"] for f in lecturas.values()))
        self.assertEqual((resumen["fallas"], resumen["con_valor"], resumen["en_reporte"], resumen["reporte"]),
                         (["reporte"], 0, None, None))
        self.assertEqual(resumen["alertas"], {"amarillo": 2, "naranja": 0, "rojo": 0})
        self.assertIn("reporte: el de 2026-12-18 19:00 falló (HTTPError: HTTP Error 500: Error)", resumen["avisos"])

    def test_reporte_sin_valores_es_falla_pero_da_los_rios(self):
        red = _Red(reportes={("2026-12-18", "19:00"): REPORTE_VACIO})
        conn, red, resumen = self.correr(red=red)
        self.assertIsInstance(self.excepcion, RuntimeError)
        self.assertEqual(resumen["fallas"], ["reporte"])
        self.assertEqual(red.urls("reporte"), [fuente.url_reporte(D18, 19)])   # de día no se pide otro
        self.assertIn("reporte: el de 2026-12-18 19:00 no trae ningún valor", resumen["avisos"])
        self.assertEqual(self.catalogo(conn)["47E01126"]["rio"], "Tumbes")   # el río sale igual del reporte vacío
        self.assertEqual(len(red.urls("detalle")), tarea.MAX_DETALLES)

    def test_a_medianoche_fecha_las_de_ayer_con_el_reporte_de_las_23(self):
        # 18-12 00:10 en Lima: el reporte de las 00:00 ya trae 34 valores (las que leyeron a las 00:00) y no
        # trae las que siguen en las 22:00 o 23:00 del 17; esas salen del reporte de las 23:00 del 17
        red = _Red(lista=_lista_de_medianoche(),
                   reportes={("2026-12-18", "00:00"): REPORTE_00, ("2026-12-17", "23:00"): REPORTE_19})
        conn, red, resumen = self.correr(red=red, ahora=MEDIANOCHE)
        self.assertIsNone(self.excepcion)
        self.assertEqual(red.urls("reporte"), [fuente.url_reporte(D18, 0), fuente.url_reporte(D17, 23)])
        self.assertEqual((resumen["reporte"], resumen["reporte_anterior"], resumen["en_reporte"]),
                         ("2026-12-18 00:00", "2026-12-17 23:00", 76))
        self.assertEqual((resumen["con_valor"], resumen["sin_hora"], resumen["fallas"]), (74, 0, []))
        lecturas = self.lecturas(conn)
        self.assertEqual((lecturas["231101"]["fecha_hora"], lecturas["231101"]["valor"]),
                         (_peru(2026, 12, 17, 22), 4221.1148))
        self.assertEqual(lecturas["214800"]["fecha_hora"], _peru(2026, 12, 18, 0))
        self.assertIsNotNone(lecturas["214800"]["valor"])

    def test_a_medianoche_un_reporte_de_hoy_vacio_no_es_falla(self):
        red = _Red(lista=_lista_de_medianoche(),
                   reportes={("2026-12-18", "00:00"): REPORTE_VACIO, ("2026-12-17", "23:00"): REPORTE_19})
        _, _, resumen = self.correr(red=red, ahora=MEDIANOCHE)
        self.assertIsNone(self.excepcion)
        self.assertEqual((resumen["con_valor"], resumen["fallas"]), (40, []))   # las 40 del reporte de ayer

    def test_si_falla_el_de_ayer_las_lecturas_de_ayer_cuentan_sin_hora(self):
        url = fuente.url_reporte(D17, 23)
        red = _Red(lista=_lista_de_medianoche(),
                   reportes={("2026-12-18", "00:00"): REPORTE_00, ("2026-12-17", "23:00"): _http_error(url, 503)})
        conn, red, resumen = self.correr(red=red, ahora=MEDIANOCHE)
        self.assertIsNone(self.excepcion)                    # el de la hora en curso respondió con valores
        self.assertEqual(len(red.urls("reporte")), 1 + _http.INTENTOS)
        self.assertEqual((resumen["con_valor"], resumen["sin_hora"], resumen["reporte_anterior"]), (34, 40, None))
        self.assertEqual(resumen["fallas"], [])
        texto = "\n".join(resumen["avisos"])
        self.assertIn("reporte: el de 2026-12-17 23:00 falló (HTTPError", texto)
        self.assertIn("reporte: 40 lecturas del 2026-12-17 van sin valor (falló el reporte de las 23:00 de ese día)",
                      texto)
        self.assertIsNone(self.lecturas(conn)["231101"]["valor"])

    def test_si_falla_el_de_la_hora_en_curso_igual_se_usa_el_de_ayer(self):
        url = fuente.url_reporte(D18, 0)
        red = _Red(lista=_lista_de_medianoche(),
                   reportes={("2026-12-18", "00:00"): _http_error(url, 502), ("2026-12-17", "23:00"): REPORTE_19})
        conn, _, resumen = self.correr(red=red, ahora=MEDIANOCHE)
        self.assertIsInstance(self.excepcion, RuntimeError)
        self.assertEqual((resumen["fallas"], resumen["reporte"], resumen["reporte_anterior"], resumen["con_valor"]),
                         (["reporte"], None, "2026-12-17 23:00", 40))
        self.assertEqual(self.lecturas(conn)["231101"]["valor"], 4221.1148)
        self.assertEqual(self.catalogo(conn)["231101"]["rio"], "Pachitea")   # el catálogo sale del de ayer

    def test_valores_sin_fechar_dejan_aviso(self):
        red = _Red(lista=_lista({"214800": {"lastDate": "2026-12-18T20:00:00"}}))
        conn, _, resumen = self.correr(red=red)   # 20:00 es más nueva que el reporte de las 19:00
        self.assertEqual((resumen["sin_hora"], resumen["con_valor"]), (1, 73))
        self.assertIn("reporte: valores sin fechar: 1", "\n".join(resumen["avisos"]))
        lec = self.lecturas(conn)["214800"]
        self.assertEqual((lec["fecha_hora"], lec["valor"]), (_peru(2026, 12, 18, 20), None))

    def test_solo_avisa_de_las_estaciones_nuevas_fuera_de_la_lista(self):
        _, _, resumen = self.correr(red=_Red(lista=_lista(quitar={"47E01126"})))
        self.assertEqual(resumen["solo_en_reporte"], ["240103", "47E01126"])
        avisos = [a for a in resumen["avisos"] if "no están en la lista de monitoreo" in a]
        self.assertEqual(avisos, ["reporte: estaciones que no están en la lista de monitoreo (sin lastDate no se "
                                  "pueden fechar): 47E01126"])

    def test_lectura_de_hace_mas_de_un_mes_no_se_guarda(self):
        # se insertaría y se purgaría en cada corrida; la estación sigue en el catálogo. No es un aviso: una
        # estación que dejó de leer saldría en todas las corridas
        red = _Red(lista=_lista({"105136": {"lastDate": "2026-11-01T06:00:00"}}))
        conn, _, resumen = self.correr(red=red)
        lecturas = self.lecturas(conn)
        self.assertEqual(len(lecturas), 143)
        self.assertNotIn("105136", lecturas)
        self.assertIn("117060", lecturas)   # 30-11: aún dentro de los 30 días
        self.assertEqual((len(self.catalogo(conn)), resumen["escritas"], resumen["viejas"]), (144, 143, ["105136"]))
        self.assertFalse(any("105136" in a for a in resumen["avisos"]))

    def test_departamento_de_la_tabla_estacion(self):
        # el del reporte manda; si no está en él, el de la fila de estacion con el mismo código o, si no hay,
        # el de la más cercana a menos de 11 km; más lejos no se adivina
        estaciones = {e.codigo: e for e in fuente.parse_estaciones(ESTACIONES, AHORA)[0]}
        por_codigo, cerca, lejos = FUERA_DEL_REPORTE[0], FUERA_DEL_REPORTE[1], FUERA_DEL_REPORTE[2]
        c, l = estaciones[cerca], estaciones[lejos]
        refs = [
            (por_codigo, "PIURA", None, None),                         # sin coordenadas: vale por el código
            ("X0000001", "LAMBAYEQUE", c.lat + 0.045, c.lon),           # a ~5 km
            ("X0000002", "JUNIN", c.lat + 0.5, c.lon),                  # a ~55 km: pierde con la de 5 km
            ("X0000003", "LIMA", l.lat + 0.2, l.lon),                   # a ~22 km de la tercera: no vale
            ("231101", "UCAYALI", estaciones["231101"].lat, estaciones["231101"].lon),   # el reporte dice Huánuco
        ]
        conn, _, resumen = self.correr(conn=_Conexion(refs=refs))
        catalogo = self.catalogo(conn)
        self.assertEqual([catalogo[x]["departamento"] for x in (por_codigo, cerca, lejos, "231101")],
                         ["Piura", "Lambayeque", None, "Huánuco"])
        self.assertEqual(resumen["sin_departamento"], 64)   # 69 fuera del reporte, 2 por la tabla y 3 fijas
        self.assertEqual(tarea.departamentos([estaciones[cerca]], [("X", "SAN MARTIN", c.lat, c.lon + 0.09)]),
                         {cerca: "San Martín"})                         # ~10 km: dentro del radio

    def test_departamento_fijo_de_las_que_no_tienen_vecina(self):
        # 3 estaciones de la lista del 18-12 quedan a más de 11 km de cualquier otra con departamento
        estaciones = {e.codigo: e for e in fuente.parse_estaciones(ESTACIONES, AHORA)[0]}
        lejanas = [estaciones[c] for c in tarea.DEPARTAMENTO_FIJO]
        esperado = {"230602": "Loreto", "251105": "Ucayali", "472AE494": "Apurímac"}
        self.assertEqual(tarea.departamentos(lejanas, []), esperado)
        # si más adelante aparece su código en la tabla estacion, ese manda
        self.assertEqual(tarea.departamentos(lejanas, [("251105", "JUNIN", None, None)])["251105"], "Junín")

    def test_rio_con_el_alias_de_senamhi(self):
        biavo, cajamarquino = FUERA_DEL_REPORTE[0], FUERA_DEL_REPORTE[1]
        red = _Red(detalles={biavo: _detalle(biavo, "RÍO BIAVO"), cajamarquino: _detalle(cajamarquino, "RÍO CAJAMARQUINO")})
        conn, _, _ = self.correr(red=red)
        catalogo = self.catalogo(conn)
        self.assertEqual((catalogo[biavo]["rio"], catalogo[biavo]["rio_crudo"]), ("Biabo", "RÍO BIAVO"))
        self.assertEqual((catalogo[cajamarquino]["rio"], catalogo[cajamarquino]["rio_crudo"]),
                         ("Cajamarca", "RÍO CAJAMARQUINO"))

    def test_muchos_avisos_se_recortan(self):
        malas = {c: {"latitude": 50.0} for c in CODIGOS_LISTA[:30]}
        # 114 válidas (más de MIN_ESTACIONES) y 30 descartadas con aviso
        _, _, resumen = self.correr(red=_Red(lista=_lista(malas)))
        self.assertEqual(resumen["estaciones"], 114)
        self.assertEqual(len(resumen["avisos"]), tarea.MAX_AVISOS + 1)
        self.assertTrue(resumen["avisos"][-1].startswith("... y "))

    def test_sql_no_pisa_valores_con_null(self):
        sql = re.sub(r"\s+", " ", tarea.SQL_LECTURA)
        self.assertIn("on conflict (codigo, fecha_hora) do update set", sql)
        for col in ("valor", "unidad", "umbral_rojo", "tendencia", "anomalia_pct", "nivel_alerta"):
            self.assertIn(f"{col} = coalesce(excluded.{col}, l.{col})", sql)
        self.assertIn("is distinct from", sql)
        cat = re.sub(r"\s+", " ", tarea.SQL_ESTACION)
        self.assertIn("on conflict (codigo) do update set", cat)
        for col in ("rio", "rio_crudo", "cuenca", "departamento", "sector", "detalle_en"):
            self.assertIn(f"{col} = coalesce(excluded.{col}, e.{col})", cat)
        self.assertEqual(tarea.SQL_CANDADO, "select pg_advisory_xact_lock(hashtext('hidrometria'))")
        self.assertIn("make_interval(days => %s)", tarea.SQL_PURGA)

    def test_parametros_del_sql_y_de_las_filas_coinciden(self):
        estaciones, _ = fuente.parse_estaciones(ESTACIONES, AHORA)
        reporte, _ = fuente.parse_reporte(REPORTE_19, D18, 19)
        lecturas, _ = fuente.unir(estaciones, [reporte])
        nombres = lambda sql: set(re.findall(r"%\((\w+)\)s", sql))   # noqa: E731
        self.assertEqual(nombres(tarea.SQL_LECTURA), set(tarea.filas_lectura(lecturas)[0]))
        fila = tarea.filas_catalogo(estaciones, [reporte], {}, set(), AHORA)[0]
        self.assertEqual(nombres(tarea.SQL_ESTACION), set(fila))
        self.assertEqual(tarea.SQL_CATALOGO, "select codigo, rio_crudo, detalle_en, departamento, lat, lon from "
                                             "hidro_senamhi_estacion")
        self.assertEqual(tarea.Guardada._fields, ("rio_crudo", "detalle_en", "departamento", "lat", "lon"))

    def test_atribucion_importada_y_no_copiada(self):
        self.assertIs(tarea.ATRIBUCION, senamhi_avisos.ATRIBUCION)
        for modulo in (tarea, fuente):
            texto = Path(modulo.__file__).read_text(encoding="utf-8")
            self.assertNotIn(senamhi_avisos.ATRIBUCION[:40], texto, modulo.__name__)
        # el conector no depende de la configuración ni de la ingesta
        texto = Path(fuente.__file__).read_text(encoding="utf-8")
        self.assertNotRegex(texto, r"backend\.(ingesta|config|mapas)|from \.\.")


# ---------------------------------------------------------------------------------------
# Migración, schema.sql y celery_app (texto)
# ---------------------------------------------------------------------------------------
COLUMNAS_VISTA = ("codigo", "estacion", "rio", "cuenca", "departamento", "lat", "lon", "fecha_hora", "valor",
                  "unidad", "umbral_rojo", "tendencia", "anomalia_pct", "nivel_alerta", "variable")


def _plano(sql: str) -> str:
    """Sin comentarios, con los espacios colapsados y sin el esquema public."""
    sql = re.sub(r"--[^\n]*", "", sql)
    return re.sub(r"\s+", " ", sql).replace("public.", "").strip()


def _vocabularios(sql: str) -> dict:
    """{columna: (valores...)} de los CHECK 'col text check (col in (...))'."""
    return {col: tuple(re.findall(r"'([^']*)'", valores))
            for col, valores in re.findall(r"(\w+) text check \(\1 in \(([^)]*)\)\)", sql)}


@unittest.skipUnless(SUPABASE.is_dir(), "sin la carpeta supabase/")
# ---------------------------------------------------------------------------------------
# Respaldo: la capa de estaciones del GeoServer cuando la API no responde
# ---------------------------------------------------------------------------------------
def _capa(cambios: dict | None = None, quitar=(), ids: dict | None = None) -> bytes:
    """La capa real con cambios de propiedades por código del id ({codigo: {campo: valor}}) y ids cambiados. Sin
    las de `quitar`, como una capa que de verdad las perdió (su totalFeatures, el de las que quedan)."""
    fc = json.loads(CAPA)
    feats = []
    for f in fc["features"]:
        codigo = f["id"].split(".", 1)[1]
        if codigo in quitar:
            continue
        f["properties"].update((cambios or {}).get(codigo, {}))
        f["id"] = "estaciones_monitoreo." + (ids or {}).get(codigo, codigo)
        feats.append(f)
    return json.dumps({**fc, "features": feats, "totalFeatures": len(feats)}).encode("utf-8")


PUNTOS = {c: (g.lat, g.lon) for c, g in _catalogo_de_la_api().items()}


class TestCapaEstaciones(unittest.TestCase):
    def test_la_muestra_real(self):
        estaciones, avisos, sueltas = fuente.parse_capa_estaciones(CAPA, AHORA_CAPA, PUNTOS)
        por = {e.codigo: e for e in estaciones}
        # las 144 del catálogo calzan por coordenada y por id; TAMSHIYACU (240103) no está: suelta, sin aviso
        self.assertEqual((sorted(por), avisos), (CODIGOS_LISTA, []))
        self.assertEqual(sueltas, ["240103 TAMSHIYACU (-4.0032, -73.1614): no está en el catálogo"])
        self.assertEqual(Counter(e.nivel_alerta for e in estaciones), {"normal": 141, "amarillo": 2, "naranja": 1})
        self.assertEqual(Counter(e.variable for e in estaciones), {"FLOW": 79, "LEVEL": 46, "BOTH": 19})
        # HUALLAPE: 7,23 m a las 13:00 con el amarillo en 7,2 (la API decía NORMAL); fecha_hora en UTC -> Lima
        h = por["472A571A"]
        self.assertEqual((h.nombre, h.nivel_alerta, h.ultima), ("HUALLAPE", "amarillo", _peru(2026, 12, 21, 13)))
        self.assertEqual((por["231101"].nivel_alerta, por["250101"].nivel_alerta), ("naranja", "amarillo"))
        e = por["105136"]
        self.assertEqual((e.nombre, e.zona, e.variable, e.departamento, e.cuenca, e.nivel_desconocido),
                         ("SAUZAL", "01", "LEVEL", "CAJAMARCA", "Cuenca Chamaya", None))
        self.assertEqual((e.lat, e.lon), PUNTOS["105136"])   # la coordenada del catálogo
        self.assertEqual(fuente.al_dia([x.ultima for x in estaciones], AHORA_CAPA), (75, 138))

    def test_el_id_y_el_punto_se_contradicen(self):
        # dos ids cruzados: el punto dice una estación y el id otra; ninguna de las dos se usa
        cuerpo = _capa(ids={"105136": "47E01126", "47E01126": "105136"})
        estaciones, avisos, sueltas = fuente.parse_capa_estaciones(cuerpo, AHORA_CAPA, PUNTOS)
        self.assertEqual(len(estaciones), 142)
        self.assertNotIn("105136", {e.codigo for e in estaciones})
        self.assertIn("SAUZAL (-5.7717, -79.3977): su punto es el de 105136 en el catálogo y su id dice 47E01126; "
                      "no se usa", avisos)
        self.assertEqual(len(sueltas), 3)

    def test_codigo_nuevo_con_el_punto_de_siempre(self):
        # SENAMHI cambió el código de 6 estaciones con su web nueva: si pasa con otra, la capa trae el id nuevo en
        # el punto de siempre. Antes se descartaba y PUERTO INCA (231101, en naranja) salía del cálculo.
        cuerpo = _capa(ids={"231101": "47A1B2C3"})
        estaciones, avisos, sueltas = fuente.parse_capa_estaciones(cuerpo, AHORA_CAPA, PUNTOS)
        por = {e.codigo: e for e in estaciones}
        self.assertEqual(len(estaciones), 144)
        self.assertEqual((por["231101"].nivel_alerta, (por["231101"].lat, por["231101"].lon)), ("naranja", PUNTOS["231101"]))
        self.assertEqual(avisos, ["231101 (PUERTO INCA): su id dice 47A1B2C3, que no está en el catálogo (¿cambió de "
                                  "código?); se toma por el punto"])
        self.assertEqual(sueltas, ["240103 TAMSHIYACU (-4.0032, -73.1614): no está en el catálogo"])

    def test_sin_el_punto_exacto_vale_el_id_cercano(self):
        lat, lon = PUNTOS["105136"]
        cerca, lejos = _capa({"105136": {"latitud": lat + 0.005}, "47E01126": {"longitud": -80.0}}), None
        estaciones, avisos, sueltas = fuente.parse_capa_estaciones(cerca, AHORA_CAPA, PUNTOS)
        e = next(x for x in estaciones if x.codigo == "105136")
        self.assertEqual((e.lat, e.lon), (lat, lon))
        self.assertTrue(any(a.startswith("105136 (SAUZAL): su punto está a 0.56 km del guardado") for a in avisos))
        self.assertTrue(any("47E01126" in s and "km en el catálogo" in s for s in sueltas))   # a ~20 km: no

    def test_capa_rara_o_vacia(self):
        xml = b'<?xml version="1.0" ?><ServiceExceptionReport version="1.2.0"></ServiceExceptionReport>'
        for cuerpo in (xml, b'{"type": "Feature"}', json.dumps({"type": "FeatureCollection", "features": []}).encode()):
            with self.assertRaises(ValueError, msg=cuerpo[:30]):
                fuente.parse_capa_estaciones(cuerpo, AHORA_CAPA, PUNTOS)
        with self.assertRaisesRegex(ValueError, "sin catálogo"):
            fuente.parse_capa_estaciones(CAPA, AHORA_CAPA, {})

    def test_niveles_desconocidos(self):
        estaciones, avisos, _ = fuente.parse_capa_estaciones(_capa({"105136": {"nivel": 7}}), AHORA_CAPA, PUNTOS)
        e = next(x for x in estaciones if x.codigo == "105136")
        self.assertEqual((e.nivel_alerta, e.nivel_desconocido), (None, "7"))
        self.assertIn("105136 (SAUZAL): nivel desconocido (7); queda sin nivel", avisos)
        todas = {c: {"nivel": "ROJO"} for c in CODIGOS_LISTA[:40]}
        with self.assertRaisesRegex(ValueError, "nivel desconocido en 40 de 145"):
            fuente.parse_capa_estaciones(_capa(todas), AHORA_CAPA, PUNTOS)
        self.assertEqual([fuente.nivel_capa(v) for v in (0, 1, "2", 3.0, None)],
                         ["normal", "amarillo", "naranja", "rojo", None])
        for raro in (True, 4, -1, "1.5", "x"):
            with self.assertRaises(ValueError, msg=raro):
                fuente.nivel_capa(raro)

    def test_hora_en_el_futuro_queda_sin_lectura(self):
        cuerpo = _capa({"105136": {"fecha_hora": "2026-12-21T22:00:00Z"}, "47E01126": {"fecha_hora": "ayer"}})
        estaciones, avisos, _ = fuente.parse_capa_estaciones(cuerpo, AHORA_CAPA, PUNTOS)
        por = {e.codigo: e for e in estaciones}
        self.assertEqual((por["105136"].ultima, por["47E01126"].ultima), (None, None))
        self.assertEqual(len(avisos), 2)

    def test_capa_vieja(self):
        # la misma capa 3 h más tarde: la más nueva (13:00) ya tiene 4 h; 15 h más tarde, ninguna es de hoy
        for horas in (3, 15):
            with self.assertRaisesRegex(fuente.CapaVieja, "no es un dato de hoy"):
                fuente.parse_capa_estaciones(CAPA, AHORA_CAPA + timedelta(hours=horas), PUNTOS)
        # el criterio: al menos la cuarta parte con una lectura de 3 h o menos y más de la mitad con una de 14 h
        hora = lambda h: AHORA_CAPA - timedelta(hours=h)   # noqa: E731
        self.assertEqual(fuente.al_dia([hora(1)] * 25 + [hora(10)] * 26 + [hora(20)] * 49, AHORA_CAPA), (25, 51))
        for horas in ([hora(1)] * 24 + [hora(10)] * 76,          # 24 % frescas
                      [hora(1)] * 30 + [hora(10)] * 20 + [None] * 50):   # 50 % de hoy: no más de la mitad
            with self.assertRaises(fuente.CapaVieja):
                fuente.al_dia(horas, AHORA_CAPA)

    def test_control_de_la_red_sin_catalogo(self):
        self.assertEqual(fuente.parse_red_al_dia(CAPA, AHORA_CAPA), "145 estaciones, 75 con una lectura de 3 h o menos")
        with self.assertRaises(fuente.CapaVieja):
            fuente.parse_red_al_dia(CAPA, AHORA_CAPA + timedelta(hours=4))
        with self.assertRaisesRegex(ValueError, "solo 45 estaciones"):
            fuente.parse_red_al_dia(_capa(quitar=CODIGOS_LISTA[:100]), AHORA_CAPA)

    def test_respuesta_recortada(self):
        # Un tope de la GeoServer corta la respuesta sin error: totalFeatures dice cuántas encontró la consulta.
        # Con 135 de 145 pasaba (el mínimo es MIN_ESTACIONES) y las que faltan quedaban sin la lectura de hoy.
        recortada = json.loads(_capa(quitar=CODIGOS_LISTA[:10]))
        recortada["totalFeatures"] = 145
        cuerpo = json.dumps(recortada).encode("utf-8")
        with self.assertRaisesRegex(ValueError, "trajo 135 de 145 elementos; la respuesta vino recortada"):
            fuente.parse_capa_estaciones(cuerpo, AHORA_CAPA, PUNTOS)
        with self.assertRaisesRegex(ValueError, "trajo 135 de 145 elementos; la respuesta vino recortada"):
            fuente.parse_red_al_dia(cuerpo, AHORA_CAPA)

    def test_url_de_la_capa(self):
        self.assertEqual(fuente.url_capa(fuente.CAPA_ESTACIONES),
                         "https://idesep.senamhi.gob.pe/geoserver/ows?service=WFS&version=1.0.0&request=GetFeature"
                         "&typeName=g_dbphisis%3Aestaciones_monitoreo&outputFormat=application%2Fjson")


class TestTareaConRespaldo(_ConTarea):
    """La tarea con la lista de la API caída (como desde Railway) y la capa del GeoServer respondiendo."""

    def correr_respaldo(self, capa=CAPA, catalogo=None, ahora=AHORA_CAPA):
        red = _Red(lista=urllib.error.URLError(TimeoutError("timed out")), capa=capa)
        return self.correr(red=red, conn=_Conexion(catalogo=catalogo or _catalogo_de_la_api()), ahora=ahora)

    def test_niveles_sin_valores_y_sin_falla(self):
        hace = AHORA_CAPA - timedelta(days=3)
        catalogo = _catalogo_de_la_api(**{"231101": _ya_guardado("RÍO PACHITEA", hace, "Huánuco", *PUNTOS["231101"])})
        conn, red, resumen = self.correr_respaldo(catalogo=catalogo)
        self.assertIsNone(self.excepcion)
        self.assertEscribio(conn)
        # la lista con sus intentos y una sola petición a la capa: sin reportes, resumen ni detalles
        self.assertEqual(len(red.urls("lista")), _http.INTENTOS)
        self.assertEqual(red.urls("capa"), [fuente.url_capa(fuente.CAPA_ESTACIONES)])
        self.assertEqual(red.urls("reporte") + red.urls("resumen") + red.urls("detalle"), [])
        self.assertEqual(self.pausas, 0)
        lecturas, catalogo_filas = self.lecturas(conn), self.catalogo(conn)
        self.assertEqual((len(lecturas), len(catalogo_filas)), (144, 144))
        self.assertTrue(all(f["valor"] is None and f["unidad"] is None for f in lecturas.values()))
        self.assertEqual(lecturas["472A571A"]["nivel_alerta"], "amarillo")
        self.assertEqual(lecturas["472A571A"]["fecha_hora"], _peru(2026, 12, 21, 13))
        # el catálogo no pierde nada: el departamento guardado se queda (None), el de la capa entra si no hay
        # ninguno (sin la tabla estacion en esta prueba) y la cuenca es la de la capa
        self.assertEqual((catalogo_filas["231101"]["departamento"], catalogo_filas["231101"]["rio_crudo"]), (None, None))
        self.assertEqual((catalogo_filas["105136"]["departamento"], catalogo_filas["105136"]["cuenca"]),
                         ("Cajamarca", "Cuenca Chamaya"))
        self.assertEqual({k: resumen[k] for k in CLAVES_RESUMEN - {"atribucion", "avisos"}}, {
            "via": "geoserver", "estaciones": 144, "en_reporte": None, "con_valor": 0, "sin_hora": 0,
            "sobre_umbral": 3, "alertas": {"amarillo": 2, "naranja": 1, "rojo": 0}, "reporte": None,
            "reporte_anterior": None, "hora": "2026-12-21T14:00:00-05:00", "con_rio": 1, "sin_rio": 143,
            "sin_departamento": 0, "detalles": [], "solo_en_reporte": [], "viejas": [], "nivel_desconocido": [],
            "sueltas": ["240103 TAMSHIYACU (-4.0032, -73.1614): no está en el catálogo"], "escritas": 144,
            "purgadas": 3, "fallas": []})
        self.assertEqual(len(resumen["avisos"]), 1)
        self.assertTrue(resumen["avisos"][0].startswith("lista: la API no respondió (URLError: <urlopen error timed "
                                                        "out>); se usó la capa g_dbphisis:estaciones_monitoreo"))

    def test_capa_vieja_es_falla(self):
        conn, red, resumen = self.correr_respaldo(ahora=AHORA_CAPA + timedelta(hours=5))
        self.assertIsInstance(self.excepcion, RuntimeError)
        self.assertEqual((resumen["fallas"], resumen["via"], resumen["estaciones"]), (["estaciones"], None, None))
        self.assertIn("CapaVieja", resumen["avisos"][1])
        self.assertEqual(conn.transaccion_de_escritura(), [])

    def test_sin_catalogo_no_hay_respaldo(self):
        conn, _, resumen = self.correr_respaldo(catalogo={"X": _ya_guardado()})
        self.assertEqual(resumen["fallas"], ["estaciones"])
        self.assertIn("sin catálogo guardado", resumen["avisos"][1])

    def test_nivel_desconocido_en_la_capa(self):
        conn, _, resumen = self.correr_respaldo(capa=_capa({"105136": {"nivel": 9}}))
        self.assertIsInstance(self.excepcion, RuntimeError)
        self.assertEqual((resumen["fallas"], resumen["nivel_desconocido"], resumen["via"]),
                         (["nivel"], ["105136"], "geoserver"))
        self.assertIsNone(self.lecturas(conn)["105136"]["nivel_alerta"])

    @unittest.skipUnless(sqlite3.sqlite_version_info >= (3, 39), "sqlite sin IS DISTINCT FROM")
    def test_una_lectura_sin_valor_no_pisa_el_valor(self):
        # SQL_LECTURA tal cual en sqlite: la API guardó 7,23 m (normal) a las 13:00; el respaldo trae la misma
        # hora sin valor y en amarillo: el valor se queda y el nivel cambia. Cuando la API vuelve, su valor
        # completa la fila.
        conn = sqlite3.connect(":memory:")
        self.addCleanup(conn.close)
        conn.create_function("now", 0, lambda: "ahora")
        conn.execute("create table hidro_senamhi_lectura (codigo text, fecha_hora text, valor real, unidad text, "
                     "umbral_rojo real, tendencia text, anomalia_pct real, nivel_alerta text, ts_captura text, "
                     "primary key (codigo, fecha_hora))")
        sql = re.sub(r"%\((\w+)\)s", r":\1", tarea.SQL_LECTURA)
        api = dict(codigo="472A571A", fecha_hora="2026-12-21 13:00", valor=7.23, unidad="m", umbral_rojo=8.6,
                   tendencia=None, anomalia_pct=None, nivel_alerta="normal")
        capa = {**api, "valor": None, "unidad": None, "umbral_rojo": None, "nivel_alerta": "amarillo"}
        leer = lambda: conn.execute("select valor, unidad, umbral_rojo, nivel_alerta "   # noqa: E731
                                    "from hidro_senamhi_lectura").fetchall()
        conn.execute(sql, api)
        self.assertEqual(conn.execute(sql, capa).rowcount, 1)
        self.assertEqual(leer(), [(7.23, "m", 8.6, "amarillo")])
        self.assertEqual(conn.execute(sql, capa).rowcount, 0)     # nada cambió: no cuenta como escrita
        conn.execute(sql, {**capa, "fecha_hora": "2026-12-21 14:00"})
        conn.execute(sql, {**api, "fecha_hora": "2026-12-21 14:00", "valor": 7.21})
        self.assertEqual(leer()[1], (7.21, "m", 8.6, "normal"))

    def test_detalles_se_cortan_con_el_servidor_caido(self):
        red = _Red(detalles={c: _http.ServidorCaido("servicios.senamhi.gob.pe no responde")
                             for c in FUERA_DEL_REPORTE})
        _, red, resumen = self.correr(red=red)
        self.assertEqual(len(red.urls("detalle")), 1)
        self.assertEqual(resumen["via"], "api")
        self.assertTrue(any("y los 24 que faltaban quedan para la próxima corrida" in a for a in resumen["avisos"]))


class TestMigracion(unittest.TestCase):
    def setUp(self):
        [self.archivo] = (SUPABASE / "migrations").glob("*_hidrometria_senamhi.sql")
        self.sql = _plano(self.archivo.read_text(encoding="utf-8"))
        texto = (SUPABASE / "schema.sql").read_text(encoding="utf-8")
        self.schema_completo = texto
        # la sección J, hasta la siguiente (las de después tienen sus propios CHECK)
        inicio = texto.index("-- J) RED HIDROMÉTRICA DE SENAMHI")
        siguiente = re.search(r"\n-- =+\n-- [A-Z]\) ", texto[inicio:])
        self.schema = _plano(texto[inicio:inicio + siguiente.start()] if siguiente else texto[inicio:])

    def test_nombre_y_orden(self):
        # va después de las que existían al escribirla (las que vengan después no importan)
        self.assertEqual(self.archivo.name, "20261218200000_hidrometria_senamhi.sql")
        self.assertGreater(self.archivo.name, "20261125120000_nombre_sifec.sql")
        self.assertTrue((SUPABASE / "migrations" / "20261125120000_nombre_sifec.sql").is_file())

    def test_solo_agrega_objetos_nuevos(self):
        permitidas = (r"create table hidro_senamhi_(estacion|lectura) \(",
                      r"create index hidro_senamhi_lectura_fecha_idx on hidro_senamhi_lectura \(fecha_hora\)",
                      r"comment on (table|view) hidro_senamhi_\w+ is ",
                      r"alter table hidro_senamhi_(estacion|lectura) enable row level security",
                      r"revoke all on hidro_senamhi_[\w, ]+ from anon, authenticated",
                      r"grant select on hidro_senamhi_[\w, ]+ to anon, authenticated",
                      r'create policy "lectura publica hidro senamhi (estacion|lectura)" on hidro_senamhi_\1 '
                      r"for select using \(true\)",
                      r"create view hidro_senamhi_actual with \(security_invoker = true\) as with ultima as \(")
        # los textos entre comillas (los comment) pueden llevar ';': se vacían antes de separar
        sentencias = [s.strip() for s in re.sub(r"'[^']*'", "''", self.sql).split(";") if s.strip()]
        self.assertEqual(len(sentencias), 15)
        for s in sentencias:
            self.assertTrue(any(re.match(p, s) for p in permitidas), s[:90])
        self.assertNotRegex(self.sql.lower(), r"\b(drop|truncate|insert|update)\b|create or replace|alter view")

    def test_seguridad_como_las_demas_tablas_publicas(self):
        for tabla in ("hidro_senamhi_estacion", "hidro_senamhi_lectura"):
            self.assertIn(f"alter table {tabla} enable row level security", self.sql)
            self.assertIn(f"on {tabla} for select using (true)", self.sql)
        self.assertIn("revoke all on hidro_senamhi_estacion, hidro_senamhi_lectura from anon, authenticated", self.sql)
        self.assertIn("grant select on hidro_senamhi_estacion, hidro_senamhi_lectura to anon, authenticated", self.sql)
        self.assertIn("revoke all on hidro_senamhi_actual from anon, authenticated", self.sql)
        self.assertIn("grant select on hidro_senamhi_actual to anon, authenticated", self.sql)
        self.assertEqual(re.findall(r"\bgrant (\w+)", self.sql), ["select", "select"])   # nunca escritura
        self.assertIn("with (security_invoker = true)", self.sql)

    def test_vista_con_las_columnas_pedidas(self):
        # última lectura de 48 h (de ella, el nivel) y la más nueva con valor de 48 h, unida solo si es de
        # hasta 6 h antes que la última
        cte = (r"with ultima as \( select distinct on \(codigo\) codigo, fecha_hora, nivel_alerta "
               r"from hidro_senamhi_lectura where fecha_hora >= now\(\) - interval '48 hours' "
               r"order by codigo, fecha_hora desc \), con_valor as \( select distinct on \(codigo\) codigo, "
               r"fecha_hora, valor, unidad, umbral_rojo, tendencia, anomalia_pct from hidro_senamhi_lectura "
               r"where valor is not null and fecha_hora >= now\(\) - interval '48 hours' "
               r"order by codigo, fecha_hora desc \) ")
        m = re.search(r"create view hidro_senamhi_actual with \(security_invoker = true\) as " + cte +
                      r"select (.*?) from ultima u join hidro_senamhi_estacion e on e\.codigo = u\.codigo "
                      r"left join con_valor v on v\.codigo = u\.codigo "
                      r"and v\.fecha_hora >= u\.fecha_hora - interval '6 hours';", self.sql)
        self.assertIsNotNone(m)
        lista = re.sub(r"\([^()]*\)", "()", m.group(1))
        nombres = tuple(c.split(" as ")[-1].split(".")[-1] for c in lista.split(", "))
        self.assertEqual(nombres, COLUMNAS_VISTA)
        self.assertIn("coalesce(v.fecha_hora, u.fecha_hora) as fecha_hora", m.group(1))
        self.assertIn("v.valor, v.unidad, v.umbral_rojo, v.tendencia, v.anomalia_pct, u.nivel_alerta", m.group(1))

    def test_vocabularios_iguales_al_conector(self):
        esperado = {"variable": fuente.VARIABLES, "unidad": fuente.UNIDADES,
                    "tendencia": tuple(fuente.TENDENCIA.values()), "nivel_alerta": fuente.NIVELES}
        self.assertEqual(_vocabularios(self.sql), esperado)
        self.assertEqual(_vocabularios(self.schema), esperado)
        self.assertIn(f"check (codigo ~ '^{fuente._CODIGO.pattern}$')", self.sql)
        self.assertIn(f"check (lat between {fuente._LAT[0]} and {fuente._LAT[1]})", self.sql)
        self.assertIn(f"check (lon between {fuente._LON[0]} and {fuente._LON[1]})", self.sql)
        self.assertIn("primary key (codigo, fecha_hora)", self.sql)
        self.assertIn("references hidro_senamhi_estacion(codigo) on delete cascade", self.sql)

    def test_schema_sql_refleja_la_migracion(self):
        def bloque(sql, inicio, fin=";"):
            i = sql.index(inicio)
            return sql[i:sql.index(fin, i)]

        for inicio in ("create view hidro_senamhi_actual", "create table hidro_senamhi_lectura",
                       "create table hidro_senamhi_estacion"):
            sin_comentarios = lambda s: re.sub(r"\s+", " ", s)   # noqa: E731
            self.assertEqual(sin_comentarios(bloque(self.schema, inicio)), sin_comentarios(bloque(self.sql, inicio)),
                             inicio)
        # en la lista de migraciones del encabezado, pendiente o ya aplicada
        self.assertRegex(self.schema_completo, r"--   20261218200000 hidrometria_senamhi +(\(pendiente de aplicar\) +)?"
                                               r"hidro_senamhi_estacion")
        self.assertIn("--   J) red hidrométrica de SENAMHI", self.schema_completo)
        for politica in ("lectura publica hidro senamhi estacion", "lectura publica hidro senamhi lectura"):
            self.assertIn(politica, self.schema)

    @unittest.skipUnless(sqlite3.sqlite_version_info >= (3, 39), "sqlite sin IS DISTINCT FROM")
    def test_las_filas_de_la_tarea_cumplen_los_check(self):
        # La tabla de lecturas de la migración en sqlite (los CHECK tal cual): lo que arma la tarea con la
        # muestra real entra, y lo que la BD debe rechazar no.
        m = re.search(r"create table hidro_senamhi_lectura \((.*?)\); create index", self.sql)
        definicion = re.sub(r"references \S+ on delete cascade", "", m.group(1)).replace("default now()", "")
        conn = sqlite3.connect(":memory:")
        self.addCleanup(conn.close)
        conn.execute(f"create table hidro_senamhi_lectura ({definicion})")
        columnas = ("codigo", "fecha_hora", "valor", "unidad", "umbral_rojo", "tendencia", "anomalia_pct",
                    "nivel_alerta")
        insertar = (f"insert into hidro_senamhi_lectura ({', '.join(columnas)}, ts_captura) "
                    f"values ({', '.join('?' * len(columnas))}, 'ahora')")
        estaciones, _ = fuente.parse_estaciones(ESTACIONES, AHORA)
        reporte, _ = fuente.parse_reporte(REPORTE_19, D18, 19)
        lecturas, _ = fuente.unir(estaciones, [reporte])
        for f in tarea.filas_lectura(lecturas):
            conn.execute(insertar, tuple(str(f[c]) if c == "fecha_hora" else f[c] for c in columnas))
        self.assertEqual(conn.execute("select count(*) from hidro_senamhi_lectura").fetchone(), (144,))
        base = dict(codigo="X1", fecha_hora="2026-12-18 19:00", valor=1.0, unidad="m3/s", umbral_rojo=None,
                    tendencia=None, anomalia_pct=None, nivel_alerta="normal")
        for cambio in ({"unidad": "l/s"}, {"tendencia": "sube"}, {"nivel_alerta": "verde"},
                       {"unidad": None}, {"valor": -1.0}, {"nivel_alerta": "NORMAL"}):
            fila = {**base, **cambio}
            with self.assertRaises(sqlite3.IntegrityError, msg=cambio):
                conn.execute(insertar, tuple(fila[c] for c in columnas))
        conn.execute(insertar, tuple({**base, "codigo": "X2", "unidad": "m", "valor": -0.3}[c] for c in columnas))


class TestCelery(unittest.TestCase):
    """
    celery no está instalado fuera del contenedor: los límites y la programación están en backend/tareas.py
    (sin celery; test_operacion revisa la tabla entera) y de celery_app se revisa el texto.
    """

    def setUp(self):
        self.texto = (RAIZ / "backend" / "celery_app.py").read_text(encoding="utf-8")

    def test_tarea_y_programacion(self):
        t = tareas.TAREAS["hidrometria"]
        # cada hora, la primera al arrancar (Programador), y la programa todo worker con 'todas'
        self.assertEqual((t.nombre_celery, t.intervalo_s, t.arranque_s, t.opcional),
                         ("backend.celery_app.hidrometria", 3600, 0, False))
        self.assertIn("hidrometria", tareas.leer_tareas("todas")[0])
        self.assertIn("from backend.ingesta.hidrometria import actualizar", self.texto)
        self.assertIn("  - hidrometria:", self.texto)   # en la lista de tareas del docstring

    def test_el_latido_cabe_en_el_limite(self):
        # Peor caso: lista y los dos reportes de madrugada colgados (3 intentos de TIMEOUT s y esperas de 2 y
        # 4 s cada uno); o un pedido (resumen o detalle, con su pausa) que empieza justo antes de PLAZO_S:
        # después de PLAZO_S no empieza ninguno más.
        self.assertEqual(fuente.reportes_a_pedir(MEDIANOCHE), [(D18, 0), (D17, 23)])   # nunca más de dos
        pedido = _http.INTENTOS * _http.TIMEOUT + sum(2 ** i for i in range(1, _http.INTENTOS))
        # o la lista colgada y después el respaldo colgado (INTENTOS_CAPA intentos)
        capa = fuente.INTENTOS_CAPA * _http.TIMEOUT + sum(2 ** i for i in range(1, fuente.INTENTOS_CAPA))
        peor = max(3 * pedido, tarea.PLAZO_S + fuente.PAUSA_S + pedido, pedido + capa)
        soft = tareas.TAREAS["hidrometria"].soft_s
        self.assertGreaterEqual(soft, peor + 30, (soft, peor))


if __name__ == "__main__":
    unittest.main()
