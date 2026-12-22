"""
Lluvia nacional: capa de umbrales de SENAMHI (WFS), fechas del visor de lluvia observada y
huella de prec_1_all_points, emparejamiento con nuestra tabla estacion y la tarea
'lluvia_nacional' con la BD simulada (incluidos el latido anterior, la serie horaria de
lectura_lluvia, la lluvia de 6 h y las alertas de lluvia). La regla de conflicto de la serie se
prueba con la sentencia de verdad sobre sqlite3. Sin red ni psycopg: solo librería estándar.
"""
import json
import logging
import os
import re
import sqlite3
import unittest
from contextlib import contextmanager
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
from unittest import mock

from backend import config
from backend.connectors import _http
from backend.connectors import senamhi_umbrales as su
from backend.connectors.senamhi import HORA_PERU, clave_ts
from backend.ingesta import lluvia_nacional as tarea
from backend.ingesta.guardar import SQL_LATIDO
from backend.ingesta.lluvia_nacional import EstacionRef

SUPABASE = Path(__file__).resolve().parents[2] / "supabase"   # no está en la imagen del worker

# 22-09-2026 19:40 en Lima
AHORA = datetime(2026, 9, 23, 0, 40, tzinfo=timezone.utc)


def _punto(nombre, lon, lat, pp=0, umbral=5, pp_acum=0, hora="19:00:00", fecha="22/09/2026",
           departamento="CAJAMARCA", alt=2500):
    return {"type": "Feature", "id": "umbrales_precipitacion.fid-x",
            "geometry": {"type": "Point", "coordinates": [lon, lat, alt]}, "geometry_name": "geom",
            "properties": {"nombre": nombre, "pp": pp, "umbral": umbral, "pp_acum": pp_acum,
                           "umb_acum": None if umbral is None else umbral * 3, "hora": hora, "fecha": fecha,
                           "departamento": departamento, "provincia": "P", "distrito": "D",
                           "cuenca": "C", "control": 2}}


def _coleccion(*features):
    return json.dumps({"type": "FeatureCollection", "totalFeatures": len(features),
                       "features": list(features),
                       "crs": {"type": "name", "properties": {"name": "urn:ogc:def:crs:EPSG::4326"}}})


# Extracto literal de la respuesta real del 22-09-2026 a las 19:4x (9 de 216 puntos): dos
# "CABO INGA" homónimos a 400 m, la ñ mal codificada de AYMAÑA, una estación trabada desde
# la 01:00 (VON HUMBOLDT), otra atrasada (BAMBAMARCA H GORE a las 14:00) y una lloviendo.
REAL = (
    '{"type":"FeatureCollection","features":['
    '{"type":"Feature","id":"umbrales_precipitacion.fid-5ad84ba9_1a0cba83b22_-1ec0","geometry":{"type":"Point","coordinates":[-80.40182,-3.97594,228]},"geometry_name":"geom","properties":{"nombre":"CABO INGA","pp":1,"umbral":15,"pp_acum":1,"umb_acum":45,"hora":"18:00:00","fecha":"22/09/2026","departamento":"TUMBES","provincia":"TUMBES","distrito":"SAN JACINTO","cuenca":"Cuenca Tumbes","control":3}},'
    '{"type":"Feature","id":"umbrales_precipitacion.fid-5ad84ba9_1a0cba83b22_-1ebe","geometry":{"type":"Point","coordinates":[-80.39898,-3.97972,143]},"geometry_name":"geom","properties":{"nombre":"CABO INGA","pp":0.9,"umbral":15,"pp_acum":0.9,"umb_acum":45,"hora":"18:00:00","fecha":"22/09/2026","departamento":"TUMBES","provincia":"TUMBES","distrito":"SAN JACINTO","cuenca":"Cuenca Tumbes","control":3}},'
    '{"type":"Feature","id":"umbrales_precipitacion.fid-5ad84ba9_1a0cba83b22_-1e97","geometry":{"type":"Point","coordinates":[-72.89331,-15.21134,2683]},"geometry_name":"geom","properties":{"nombre":"COTAHUASI","pp":0,"umbral":5,"pp_acum":29.1,"umb_acum":15,"hora":"18:00:00","fecha":"22/09/2026","departamento":"AREQUIPA","provincia":"LA UNION","distrito":"COTAHUASI","cuenca":"Cuenca Ocoña","control":3}},'
    '{"type":"Feature","id":"umbrales_precipitacion.fid-5ad84ba9_1a0cba83b22_-1e7f","geometry":{"type":"Point","coordinates":[-78.52073,-7.09094,2906]},"geometry_name":"geom","properties":{"nombre":"RIO GRANDE GORE","pp":0,"umbral":5,"pp_acum":0,"umb_acum":15,"hora":"18:00:00","fecha":"22/09/2026","departamento":"CAJAMARCA","provincia":"CAJAMARCA","distrito":"LOS BAÑOS DEL INCA","cuenca":"Cuenca Crisnejas","control":3}},'
    '{"type":"Feature","id":"umbrales_precipitacion.fid-5ad84ba9_1a0cba83b22_-1e5b","geometry":{"type":"Point","coordinates":[-78.52363,-6.67996,2565]},"geometry_name":"geom","properties":{"nombre":"BAMBAMARCA GORE","pp":0,"umbral":5,"pp_acum":0,"umb_acum":15,"hora":"19:00:00","fecha":"22/09/2026","departamento":"CAJAMARCA","provincia":"HUALGAYOC","distrito":"BAMBAMARCA","cuenca":"Intercuenca Alto Marañón IV","control":2}},'
    '{"type":"Feature","id":"umbrales_precipitacion.fid-5ad84ba9_1a0cba83b22_-1e42","geometry":{"type":"Point","coordinates":[-76.93931,-12.08221,247]},"geometry_name":"geom","properties":{"nombre":"VON HUMBOLDT","pp":0,"umbral":1,"pp_acum":0,"umb_acum":3,"hora":"01:00:00","fecha":"22/09/2026","departamento":"LIMA","provincia":"LIMA","distrito":"LA MOLINA","cuenca":"Cuenca Rimac","control":4}},'
    '{"type":"Feature","id":"umbrales_precipitacion.fid-5ad84ba9_1a0cba83b22_-1e2e","geometry":{"type":"Point","coordinates":[-70.66759,-13.87279,4175]},"geometry_name":"geom","properties":{"nombre":"AYMAÃ±A","pp":0,"umbral":4,"pp_acum":0.1,"umb_acum":12,"hora":"19:00:00","fecha":"22/09/2026","departamento":"PUNO","provincia":"CARABAYA","distrito":"CORANI","cuenca":"Cuenca Inambari","control":2}},'
    '{"type":"Feature","id":"umbrales_precipitacion.fid-5ad84ba9_1a0cba83b22_-1e19","geometry":{"type":"Point","coordinates":[-78.54119,-6.66975,2866]},"geometry_name":"geom","properties":{"nombre":"BAMBAMARCA H GORE","pp":0,"umbral":5,"pp_acum":0.3,"umb_acum":15,"hora":"14:00:00","fecha":"22/09/2026","departamento":"CAJAMARCA","provincia":"HUALGAYOC","distrito":"BAMBAMARCA","cuenca":"Intercuenca Alto Marañón IV","control":4}},'
    '{"type":"Feature","id":"umbrales_precipitacion.fid-5ad84ba9_1a0cba83b22_-1e0c","geometry":{"type":"Point","coordinates":[-76.32508,-11.40443,4447]},"geometry_name":"geom","properties":{"nombre":"MARCAPOMACOCHA","pp":0.9,"umbral":5,"pp_acum":2.4,"umb_acum":15,"hora":"19:00:00","fecha":"22/09/2026","departamento":"JUNIN","provincia":"YAULI","distrito":"MARCAPOMACOCHA","cuenca":"Cuenca Mantaro","control":2}}'
    '],"totalFeatures":9,"crs":{"type":"name","properties":{"name":"urn:ogc:def:crs:EPSG::4326"}}}'
).encode("utf-8")

# Filas reales de nuestra tabla estacion para esos puntos (y vecinas que no deben ganar).
ESTACIONES_REALES = [
    EstacionRef("103043", "CABO INGA", "M", "DIFERIDO", "Tumbes", -3.97594, -80.40182),
    EstacionRef("472F00A6", "CABO INGA M", "M", "AUTOMATICA", "Tumbes", -3.97594, -80.40182),
    EstacionRef("47E01126", "CABO INGA H", "H", "AUTOMATICA", "Tumbes", -3.97873, -80.39938),
    EstacionRef("115019", "COTAHUASI", "M", "REAL", "Arequipa", -15.21134, -72.89325),
    EstacionRef("47280292", "COTAHUASI", "M", "AUTOMATICA", "Arequipa", -15.21134, -72.89331),
    EstacionRef("472645F0", "UNC CAJAMARCA", "M", "AUTOMATICA", "Cajamarca", -7.16747, -78.49307),
    EstacionRef("100015", "BAMBAMARCA", "M", "REAL", "Cajamarca", -6.67655, -78.51834),
    EstacionRef("472680EE", "BAMBAMARCA M", "M", "AUTOMATICA", "Cajamarca", -6.67981, -78.52346),
    EstacionRef("4726D092", "BAMBAMARCA H", "H", "AUTOMATICA", "Cajamarca", -6.66975, -78.54119),
    EstacionRef("472AC278", "VON HUMBOLDT", "M", "AUTOMATICA", "Lima", -12.08221, -76.93944),
    EstacionRef("4721AAE4", "AYMAÑA", "M", "AUTOMATICA", "Puno", -13.87279, -70.66759),
    EstacionRef("472D9030", "MARCAPOMACOCHA", "M", "AUTOMATICA", "Junín", -11.40443, -76.32508),
]

VISOR = """
<table><tbody>
<tr><td class="bg-info"><a href="#" class="text-light btn-block btnDate" data-corrltv="1">2026-09-21</a></td></tr>
<tr><td class=""><a href="#" class="text-light btn-block btnDate" data-corrltv="2">2026-09-20</a></td></tr>
<tr><td class=""><a href="#" class="text-light btn-block btnDate" data-corrltv="3">2026-09-19</a></td></tr>
</tbody></table>
"""

# Extracto literal de monitoreo_meteorologico:prec_1_all_points pedida con
# propertyName=estacion,prec (22-09-2026 20:27, 5 de 546 puntos): tres SAN PABLO homónimos.
PUNTOS = (
    '{"type":"FeatureCollection","totalFeatures":546,"features":['
    '{"type":"Feature","id":"prec_1_all_points.9","geometry":null,"properties":{"estacion":"SAN PABLO","prec":0}},'
    '{"type":"Feature","id":"prec_1_all_points.56","geometry":null,"properties":{"estacion":"SAN PABLO","prec":0}},'
    '{"type":"Feature","id":"prec_1_all_points.75","geometry":null,"properties":{"estacion":"SAN GABAN","prec":59.3}},'
    '{"type":"Feature","id":"prec_1_all_points.226","geometry":null,"properties":{"estacion":"SAN PABLO","prec":0}},'
    '{"type":"Feature","id":"prec_1_all_points.325","geometry":null,"properties":{"estacion":"LLAPA","prec":13.5}}'
    '],"crs":null}'
).encode("utf-8")

# Latidos de corridas anteriores (solo lo que lee resolver_fechas y algo más, como en la BD).
PREVIO_20 = {"estaciones": 216, "prec_1": "2026-09-20", "prec_1_ac07d": "2026-09-20",
             "prec_1_ac07d_desde": "2026-09-14", "prec_1_pendiente": None,
             "fechas_leidas_en": "2026-09-21T23:30:00-05:00", "prec_1_huella": "huella-del-20",
             "fallas": [], "avisos": []}
PREVIO_21 = {**PREVIO_20, "prec_1": "2026-09-21", "prec_1_ac07d": "2026-09-21",
             "prec_1_ac07d_desde": "2026-09-15", "fechas_leidas_en": "2026-09-22T19:10:00-05:00",
             "prec_1_huella": "huella-del-21"}
FECHAS_PREVIO_20 = {k: PREVIO_20[k] for k in tarea.CAMPOS_FECHAS}


def _fechas(dia: date) -> su.FechasLluviaObservada:
    return su.FechasLluviaObservada(prec_1=dia, prec_1_ac07d=dia, prec_1_ac07d_desde=dia - timedelta(days=6))


def _lima(dia, hora):
    """Hora de Lima (UTC-5) -> datetime en UTC, como lo pasa Celery."""
    return datetime(2026, 9, dia, hora, tzinfo=timezone.utc) + timedelta(hours=5)


def _por_nombre(lecturas):
    return {lec.nombre: lec for lec in lecturas}


class TestCapaUmbrales(unittest.TestCase):
    def test_respuesta_real(self):
        lecturas, avisos = su.parse_geojson(REAL, AHORA)
        self.assertEqual(avisos, [])
        self.assertEqual(len(lecturas), 9)
        # los dos CABO INGA son estaciones distintas: la clave lleva las coordenadas
        self.assertEqual(len({lec.clave for lec in lecturas}), 9)
        n = _por_nombre(lecturas)
        self.assertIn("AYMAÑA", n)   # la ñ reparada y en mayúsculas
        cota = n["COTAHUASI"]
        # pp_acum va a pp_dia (lo del día, desde la lectura de las 00:00): nunca a una lluvia de 6 h
        self.assertEqual((cota.pp_1h, cota.umbral_1h, cota.pp_dia, cota.umbral_6h), (0.0, 5.0, 29.1, 15.0))
        self.assertFalse(hasattr(cota, "pp_6h"))
        self.assertEqual((cota.lat, cota.lon, cota.altitud_m), (-15.21134, -72.89331, 2683.0))
        self.assertEqual((cota.departamento, cota.distrito, cota.cuenca), ("AREQUIPA", "COTAHUASI", "Cuenca Ocoña"))
        # 18:00 de Lima son las 23:00 UTC
        self.assertEqual(cota.medido_en.astimezone(timezone.utc), datetime(2026, 9, 22, 23, tzinfo=timezone.utc))
        self.assertEqual(n["VON HUMBOLDT"].medido_en.hour, 1)

    def test_hora_de_peru(self):
        m = su.parse_medido_en("22/09/2026", "18:00:00")
        self.assertEqual(m.utcoffset(), timedelta(hours=-5))
        self.assertEqual(su.parse_medido_en("2026-09-22Z", "07:30"), datetime(2026, 9, 22, 7, 30, tzinfo=m.tzinfo))
        for fecha, hora in (("22/09/2026", "24:00:00"), ("31/02/2026", "10:00:00"), ("", "10:00"),
                            ("22/09/2026", None), (None, "10:00")):
            self.assertIsNone(su.parse_medido_en(fecha, hora), (fecha, hora))

    def test_puntos_malos_se_descartan_sin_tumbar_el_resto(self):
        sin_geom = _punto("SIN GEOM", -78.5, -7.1)
        sin_geom["geometry"] = None
        texto = _coleccion(
            _punto("BUENA", -78.5, -7.1, pp=2.5),
            sin_geom,
            _punto("FUERA", -60.0, -7.1),
            _punto("FECHA MALA", -78.5, -7.1, fecha="ayer"),
            _punto("FUTURA", -78.5, -7.1, hora="23:00:00"),   # 23:00 de Lima = 3 h después de AHORA
            _punto("NEGATIVA", -78.4, -7.0, pp=-999, pp_acum=1.2),
            _punto("", -78.5, -7.1),
        )
        lecturas, avisos = su.parse_geojson(texto, AHORA)
        self.assertEqual(sorted(lec.nombre for lec in lecturas), ["BUENA", "NEGATIVA"])
        neg = _por_nombre(lecturas)["NEGATIVA"]
        self.assertIsNone(neg.pp_1h)        # código de error del sensor, no lluvia
        self.assertEqual(neg.pp_dia, 1.2)
        self.assertEqual(len(avisos), 6)
        for texto_aviso in ("SIN GEOM: sin coordenadas", "FUERA: coordenadas fuera del Perú",
                            "FECHA MALA: fecha u hora ilegible", "FUTURA: hora en el futuro",
                            "NEGATIVA: pp descartado", "punto 6: sin nombre"):
            self.assertTrue(any(a.startswith(texto_aviso) for a in avisos), texto_aviso)

    def test_error_de_geoserver_no_es_capa_vacia(self):
        xml = b'<?xml version="1.0"?><ServiceExceptionReport><ServiceException>Timeout</ServiceException></ServiceExceptionReport>'
        with self.assertRaises(ValueError):
            su.parse_geojson(xml)
        with self.assertRaises(ValueError):
            su.parse_geojson('{"type": "FeatureCollection"}')

    def test_reparar_texto(self):
        self.assertEqual(su.reparar_texto("AYMAÃ±A"), "AYMAÑA")
        self.assertEqual(su.reparar_texto("Peñas Ã³ptimas"), "Peñas Ã³ptimas")   # mezcla: no se toca
        self.assertEqual(su.reparar_texto("ÑAÑA"), "ÑAÑA")

    def test_descarga_con_reintentos_y_tope(self):
        pedidas = []

        def falso_get_bytes(url, max_bytes=None):
            pedidas.append((url, max_bytes))
            return REAL

        with mock.patch.object(_http, "get_bytes", falso_get_bytes):
            lecturas, _ = su.lecturas(AHORA)
        self.assertEqual(len(lecturas), 9)
        [(url, tope)] = pedidas
        self.assertTrue(url.startswith("https://idesep.senamhi.gob.pe/geoserver/g_umbrales/ows?"))
        self.assertIn("typeName=g_umbrales%3Aumbrales_precipitacion", url)
        self.assertIn("outputFormat=application%2Fjson", url)
        self.assertEqual(tope, su.MAX_BYTES_WFS)

    def test_atribucion_literal_de_senamhi(self):
        self.assertEqual(su.ATRIBUCION,
                         "Información recopilada y trabajada por el Servicio Nacional de Meteorología e "
                         "Hidrología del Perú. El uso que se le da a esta información es de mi (nuestra) "
                         "entera responsabilidad")


class TestFechasVisor(unittest.TestCase):
    def test_fechas_de_prec_1_y_del_acumulado(self):
        f = su.parse_fechas_visor(VISOR)
        self.assertEqual(f.a_json(), {"prec_1": "2026-09-21", "prec_1_ac07d": "2026-09-21",
                                      "prec_1_ac07d_desde": "2026-09-15"})

    def test_sin_fecha(self):
        with self.assertRaises(ValueError):
            su.parse_fechas_visor("<html>sin botones</html>")

    def test_fechas_incoherentes(self):
        with self.assertRaises(ValueError):
            su.parse_fechas_visor(VISOR.replace("2026-09-20", "2026-09-18"))

    def test_descarga(self):
        with mock.patch.object(_http, "get_bytes", lambda url, max_bytes=None: VISOR.encode()):
            self.assertEqual(su.fechas_lluvia_observada().prec_1, date(2026, 9, 21))


class TestHuellaPrec1(unittest.TestCase):
    def _features(self):
        return json.loads(PUNTOS)["features"]

    def _texto(self, features):
        return json.dumps({"type": "FeatureCollection", "features": features})

    def test_respuesta_real(self):
        h = su.parse_huella(PUNTOS)
        self.assertRegex(h, r"^[0-9a-f]{16}$")
        self.assertEqual(su.parse_huella(PUNTOS.decode()), h)

    def test_no_depende_del_orden_ni_del_id(self):
        fs = self._features()[::-1]
        for i, f in enumerate(fs):
            f["id"] = f"prec_1_all_points.{1000 + i}"
        self.assertEqual(su.parse_huella(self._texto(fs)), su.parse_huella(PUNTOS))

    def test_cambia_con_los_datos(self):
        base = su.parse_huella(PUNTOS)
        fs = self._features()
        fs[2]["properties"]["prec"] = 59.4          # SAN GABAN corregida
        self.assertNotEqual(su.parse_huella(self._texto(fs)), base)
        fs = self._features()
        del fs[0]                                   # uno de los tres SAN PABLO deja de venir
        self.assertNotEqual(su.parse_huella(self._texto(fs)), base)
        fs = self._features()
        fs[4]["properties"]["prec"] = None          # LLAPA sin dato no es LLAPA con 13,5
        self.assertNotEqual(su.parse_huella(self._texto(fs)), base)

    def test_capa_vacia_sin_valores_o_con_error(self):
        sin_valores = [{"type": "Feature", "properties": {"estacion": "X", "prec": None}},
                       {"type": "Feature", "properties": {"estacion": "Y", "prec": "0"}}]
        xml = b'<?xml version="1.0"?><ServiceExceptionReport><ServiceException>x</ServiceException></ServiceExceptionReport>'
        for texto in (self._texto([]), self._texto(sin_valores), xml, '{"type": "FeatureCollection"}'):
            with self.assertRaises(ValueError, msg=texto):
                su.parse_huella(texto)

    def test_descarga_con_reintentos_y_tope(self):
        pedidas = []

        def falso_get_bytes(url, max_bytes=None):
            pedidas.append((url, max_bytes))
            return PUNTOS

        with mock.patch.object(_http, "get_bytes", falso_get_bytes):
            self.assertEqual(su.huella_prec_1(), su.parse_huella(PUNTOS))
        [(url, tope)] = pedidas
        self.assertTrue(url.startswith("https://idesep.senamhi.gob.pe/geoserver/monitoreo_meteorologico/ows?"))
        self.assertIn("typeName=monitoreo_meteorologico%3Aprec_1_all_points", url)
        self.assertIn("propertyName=estacion%2Cprec", url)
        self.assertEqual(tope, su.MAX_BYTES_PUNTOS)


class TestResolverFechas(unittest.TestCase):
    """Qué fecha de la lluvia observada se guarda (el visor la calcula con el reloj)."""

    def test_de_madrugada_el_visor_adelanta_pero_los_datos_no(self):
        # 22-09 a las 03:00: el visor ya dice 21, pero el dato del 21 termina a las 07:00
        campos, avisos = tarea.resolver_fechas(PREVIO_20, _fechas(date(2026, 9, 21)), "huella-del-20", _lima(22, 3))
        self.assertEqual(campos, {**FECHAS_PREVIO_20, "prec_1_pendiente": "2026-09-21"})
        self.assertEqual(avisos, ["fechas: el visor ya anuncia el 2026-09-21, pero los datos de prec_1 siguen "
                                  "siendo los mismos: se mantiene el 2026-09-20"])

    def test_cuando_senamhi_procesa_el_dia_se_acepta(self):
        campos, avisos = tarea.resolver_fechas(PREVIO_20, _fechas(date(2026, 9, 21)), "huella-del-21", _lima(22, 9))
        self.assertEqual(campos, {"prec_1": "2026-09-21", "prec_1_ac07d": "2026-09-21",
                                  "prec_1_ac07d_desde": "2026-09-15",
                                  "fechas_leidas_en": "2026-09-22T09:00:00-05:00",
                                  "prec_1_huella": "huella-del-21", "prec_1_pendiente": None})
        self.assertEqual(avisos, [])

    def test_sin_huella_la_fecha_no_avanza(self):
        campos, avisos = tarea.resolver_fechas(PREVIO_20, _fechas(date(2026, 9, 21)), None, _lima(22, 9))
        self.assertEqual(campos, {**FECHAS_PREVIO_20, "prec_1_pendiente": "2026-09-21"})
        self.assertEqual(avisos, ["fechas: el visor ya anuncia el 2026-09-21, pero no se pudo comprobar si los "
                                  "datos de prec_1 cambiaron: se mantiene el 2026-09-20"])

    def test_misma_fecha_renueva_la_huella(self):
        # SENAMHI corrige el día en curso: la próxima medianoche se compara con lo último
        campos, avisos = tarea.resolver_fechas(PREVIO_21, _fechas(date(2026, 9, 21)), "corregida", _lima(22, 20))
        self.assertEqual((campos["prec_1"], campos["prec_1_huella"], campos["fechas_leidas_en"]),
                         ("2026-09-21", "corregida", "2026-09-22T20:00:00-05:00"))
        self.assertEqual(avisos, [])
        # sin huella en esta corrida se queda la anterior
        campos, _ = tarea.resolver_fechas(PREVIO_21, _fechas(date(2026, 9, 21)), None, _lima(22, 20))
        self.assertEqual(campos["prec_1_huella"], "huella-del-21")

    def test_sin_nada_con_que_comparar_se_acepta_el_visor(self):
        for previo in ({}, {"prec_1": "ayer", "prec_1_huella": "x"}, {"prec_1": None}):
            campos, avisos = tarea.resolver_fechas(previo, _fechas(date(2026, 9, 21)), "h", _lima(22, 3))
            self.assertEqual((campos["prec_1"], campos["prec_1_ac07d_desde"], campos["prec_1_huella"]),
                             ("2026-09-21", "2026-09-15", "h"), previo)
            self.assertEqual(avisos, [])
        # latido del formato anterior (sin huella): no hay con qué comparar
        viejo = {k: v for k, v in PREVIO_20.items() if k not in ("prec_1_huella", "fechas_leidas_en")}
        campos, _ = tarea.resolver_fechas(viejo, _fechas(date(2026, 9, 21)), "h", _lima(22, 3))
        self.assertEqual((campos["prec_1"], campos["prec_1_pendiente"]), ("2026-09-21", None))

    def test_visor_caido_conserva_las_fechas_anteriores(self):
        campos, avisos = tarea.resolver_fechas(PREVIO_20, None, None, _lima(22, 9))
        self.assertEqual(campos, {**FECHAS_PREVIO_20, "prec_1_pendiente": None})
        self.assertEqual(avisos, [])
        campos, _ = tarea.resolver_fechas({}, None, None, _lima(22, 9))
        self.assertEqual(campos, {**dict.fromkeys(tarea.CAMPOS_FECHAS), "prec_1_pendiente": None})

    def test_visor_caido_y_capa_cambiada_deja_las_fechas_vacias(self):
        campos, avisos = tarea.resolver_fechas(PREVIO_20, None, "huella-nueva", _lima(23, 9))
        self.assertEqual({k: campos[k] for k in tarea.CAMPOS_FECHAS},
                         {**dict.fromkeys(tarea.CAMPOS_FECHAS), "prec_1_huella": "huella-nueva"})
        self.assertEqual(avisos, ["fechas: la lluvia observada cambió y sin el visor no se sabe de qué día es"])
        # con la guardada de ayer el cambio es una corrección de ese día; con la misma huella nada cambió
        campos, avisos = tarea.resolver_fechas(PREVIO_21, None, "huella-nueva", _lima(22, 9))
        self.assertEqual((campos["prec_1"], campos["prec_1_huella"], avisos), ("2026-09-21", "huella-del-21", []))
        campos, avisos = tarea.resolver_fechas(PREVIO_20, None, "huella-del-20", _lima(22, 9))
        self.assertEqual((campos["prec_1"], avisos), ("2026-09-20", []))

    def test_fecha_futura_o_que_retrocede_no_se_usa(self):
        campos, avisos = tarea.resolver_fechas(PREVIO_20, _fechas(date(2026, 9, 22)), "otra", _lima(22, 9))
        self.assertEqual(campos, {**FECHAS_PREVIO_20, "prec_1_pendiente": None})
        self.assertEqual(avisos, ["fechas: el visor dice que prec_1 es del 2026-09-22, posterior a ayer "
                                  "(2026-09-21): no se usa"])
        campos, avisos = tarea.resolver_fechas(PREVIO_21, _fechas(date(2026, 9, 20)), "otra", _lima(22, 9))
        self.assertEqual(campos["prec_1"], "2026-09-21")
        self.assertEqual(avisos, ["fechas: el visor volvió al 2026-09-20 (ya se había leído el 2026-09-21): no se usa"])

    def test_ahora_si_avisa_que_senamhi_no_actualizo(self):
        # Antes se miraba la fecha del visor (siempre "ayer") y el aviso no saltaba nunca.
        # SENAMHI no procesó el 21 en todo el día 22: el 23 a la 01:00 sigue el 20.
        campos, avisos = tarea.resolver_fechas(PREVIO_20, _fechas(date(2026, 9, 22)), "huella-del-20", _lima(23, 1))
        self.assertEqual((campos["prec_1"], campos["prec_1_pendiente"]), ("2026-09-20", "2026-09-22"))
        self.assertIn("fechas: SENAMHI no ha actualizado la lluvia observada (prec_1 es del 2026-09-20)", avisos)
        # con el visor caído también
        _, avisos = tarea.resolver_fechas(PREVIO_20, None, None, _lima(23, 1))
        self.assertEqual(avisos, ["fechas: SENAMHI no ha actualizado la lluvia observada (prec_1 es del 2026-09-20)"])


class TestEmparejamiento(unittest.TestCase):
    def test_nombres(self):
        casos = [("CUTERVO GORE", "CUTERVO", (True, True)),
                 ("CASA GRANDE", "CASAGRANDE", (True, True)),
                 ("EMA PAMPA DE MAJES", "PAMPA DE MAJES", (True, True)),
                 ("CHANCAY BAÑOS", "CHANCAY BANOS", (True, True)),
                 ("CRISNEJAS", "PUENTE CRISNEJAS", (True, False)),
                 ("PUENTE CARRETERA", "PUENTE CARRETERA RAMIS", (True, False)),
                 ("RIO GRANDE GORE", "UNC CAJAMARCA", (False, False)),
                 ("SAN", "SAN MARCOS", (False, False)),   # parte común muy corta
                 ("GORE", "GORE", (False, False))]
        for a, b, esperado in casos:
            self.assertEqual(tarea.mismo_nombre(a, b), esperado, (a, b))

    def test_respuesta_real(self):
        lecturas, _ = su.parse_geojson(REAL, AHORA)
        parejas = tarea.emparejar(lecturas, ESTACIONES_REALES)
        cod = {lec.clave: parejas[lec.clave].cod for lec in lecturas}
        n = _por_nombre(lecturas)
        cabos = sorted((lec for lec in lecturas if lec.nombre == "CABO INGA"), key=lambda lec: lec.lon)
        self.assertEqual([cod[c.clave] for c in cabos], ["472F00A6", "47E01126"])   # automáticas, una cada una
        self.assertEqual(cod[n["COTAHUASI"].clave], "47280292")        # la automática, no la convencional
        self.assertEqual(cod[n["BAMBAMARCA GORE"].clave], "472680EE")
        self.assertEqual(cod[n["BAMBAMARCA H GORE"].clave], "4726D092")  # el nombre dice hidrológica
        self.assertEqual(cod[n["AYMAÑA"].clave], "4721AAE4")
        self.assertIsNone(cod[n["RIO GRANDE GORE"].clave])             # UNC CAJAMARCA está a 9 km
        self.assertEqual(parejas[n["MARCAPOMACOCHA"].clave].departamento, "Junín")
        self.assertEqual(parejas[n["RIO GRANDE GORE"].clave].departamento, "Cajamarca")

    def _lectura(self, nombre, lat, lon, departamento="LAMBAYEQUE"):
        return su.LecturaUmbral(nombre=nombre, lat=lat, lon=lon, altitud_m=None, departamento=departamento,
                                provincia=None, distrito=None, cuenca=None, pp_1h=0.0, umbral_1h=5.0,
                                pp_dia=0.0, umbral_6h=15.0, medido_en=AHORA)

    def test_misma_posicion_con_otro_nombre_solo_si_es_automatica(self):
        olmos = self._lectura("OLMOS", -5.83714, -79.81911)
        auto = EstacionRef("4726F67E", "PASABAR", "M", "AUTOMATICA", "Lambayeque", -5.83714, -79.81911)
        conv = EstacionRef("105076", "PASABAR", "M", "REAL", "Lambayeque", -5.83714, -79.81911)
        self.assertEqual(tarea.emparejar([olmos], [conv, auto])[olmos.clave].cod, "4726F67E")
        self.assertIsNone(tarea.emparejar([olmos], [conv])[olmos.clave].cod)
        lejos = EstacionRef("X", "PASABAR", "M", "AUTOMATICA", "Lambayeque", -5.8380, -79.8191)   # ~95 m
        self.assertIsNone(tarea.emparejar([olmos], [lejos])[olmos.clave].cod)

    def test_mismo_nombre_pero_lejos(self):
        lec = self._lectura("HUAYHUAHUASI", -14.65517, -71.52614, "CUSCO")
        e = EstacionRef("114124", "HUAYHUAHUASI", "M", "AUTOMATICA", "Cusco", -14.67242, -71.51991)   # 2 km
        self.assertIsNone(tarea.emparejar([lec], [e])[lec.clave].cod)

    def test_una_estacion_no_se_asigna_dos_veces(self):
        eha = self._lectura("SALITRAL EHA", -5.34602, -79.83761, "PIURA")
        otra = self._lectura("SALITRAL", -5.34588, -79.83794, "PIURA")   # a 40 m, no está en la tabla
        e = EstacionRef("47E067B6", "SALITRAL", "H", "AUTOMATICA", "Piura", -5.34602, -79.83761)
        parejas = tarea.emparejar([otra, eha], [e])
        self.assertEqual((parejas[eha.clave].cod, parejas[otra.clave].cod), ("47E067B6", None))

    def test_departamento_de_la_estacion_mas_cercana_si_la_capa_no_lo_trae(self):
        lec = self._lectura("NUEVA", -7.10, -78.60, departamento=None)
        e = EstacionRef("X", "OTRA", "M", "REAL", "Cajamarca", -7.20, -78.50)   # 15 km: no es pareja
        pareja = tarea.emparejar([lec], [e])[lec.clave]
        self.assertEqual((pareja.cod, pareja.departamento), (None, "Cajamarca"))
        # la capa escribe 'SAN MARTIN': se guarda el nombre canónico
        lec2 = self._lectura("TOCACHE", -8.2, -76.5, departamento="SAN MARTIN")
        self.assertEqual(tarea.emparejar([lec2], [])[lec2.clave].departamento, "San Martín")


class _Cursor:
    def __init__(self, conn):
        self.conn, self.ultima, self.ultimos, self.rowcount = conn, None, None, -1

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False

    def execute(self, sql, params=None):
        self.conn.registro.append((sql, params))
        self.ultima, self.ultimos = sql, params
        self.rowcount = {tarea.SQL_PURGA: 2, tarea.SQL_PURGA_SERIE: 5}.get(sql, 1)

    def executemany(self, sql, filas):
        filas = list(filas)
        self.conn.registro.append((sql, filas))
        # psycopg 3 suma las filas afectadas de todo el executemany
        self.rowcount = self.conn.serie_hora(filas) if sql == tarea.SQL_SERIE_HORA else len(filas)

    def fetchall(self):
        if self.ultima == tarea.SQL_LLUVIA_VIGENTE:
            return self.conn.vigentes_en_bd(self.ultimos[0])
        if self.ultima == tarea.SQL_SERIE_LLUVIA:
            cods, desde = self.ultimos
            return [(cod, medido, mm) for (cod, _), (medido, mm, _) in self.conn.lluvia.items()
                    if cod in cods and medido > desde and mm is not None]
        assert self.ultima == tarea.SQL_ESTACIONES, self.ultima
        return [(e.cod, e.nombre, e.tipo, e.estado, e.departamento, e.lat, e.lon) for e in self.conn.estaciones]

    def fetchone(self):
        if self.ultima == tarea.SQL_HAY_ALERTA_LLUVIA:
            return (self.conn.migrada,)
        if self.ultima == tarea.SQL_HAY_PP_DIA:
            return (self.conn.con_dia,)
        assert self.ultima == tarea.SQL_LATIDO_PREVIO, self.ultima
        return None if self.conn.latido is None else (self.conn.latido,)   # jsonb ya decodificado


class _Conexion:
    """
    Anota cada sentencia. migrada: si la migración de alertas de lluvia está aplicada; con_dia: si
    existe la columna lluvia_senamhi.pp_dia. en_bd: {clave: fila de SQL_LLUVIA_SENAMHI} que la BD
    tiene después del upsert y que manda sobre lo que trajo la capa (una lectura más nueva, o una
    estación que no vino). serie: filas (cod, medido_en, precip_mm) de lectura_lluvia que ya guardó la
    ingesta (con temperatura).
    """

    def __init__(self, estaciones, latido=None, migrada=True, en_bd=None, serie=(), con_dia=True):
        self.estaciones, self.latido, self.registro = estaciones, latido, []
        self.migrada, self.en_bd, self.con_dia = migrada, en_bd or {}, con_dia
        # lectura_lluvia: {(cod, ts): (medido_en, precip_mm, temp_c)}
        self.lluvia = {(cod, clave_ts(medido)): (medido, mm, 15.0) for cod, medido, mm in serie}

    def cursor(self):
        return _Cursor(self)

    def params(self, sql):
        return [p for s, p in self.registro if s == sql]

    def sentencias(self):
        return [s for s, _ in self.registro]

    def subidas(self):
        """Las filas de cada upsert de lluvia_senamhi (con pp_dia o sin él)."""
        return [p for s, p in self.registro if s in (tarea.SQL_LLUVIA_SENAMHI, tarea.SQL_LLUVIA_SENAMHI_DIA)]

    def serie_hora(self, filas):
        """SQL_SERIE_HORA sobre la BD simulada (la regla la prueba sqlite con la sentencia de verdad)."""
        cambiadas = 0
        for cod, ts, medido, mm in filas:
            previa = self.lluvia.get((cod, ts))
            if previa is None:
                self.lluvia[(cod, ts)] = (medido, mm, None)
            elif previa[1] is None:
                self.lluvia[(cod, ts)] = (previa[0], mm, previa[2])
            else:
                continue
            cambiadas += 1
        return cambiadas

    def vigentes_en_bd(self, desde):
        """
        SQL_LLUVIA_VIGENTE sobre la BD simulada: el último upsert más en_bd, con su filtro y el
        orden de sus columnas (el texto lo fija test_sql_fija_tipo_y_nivel).
        """
        subidas = self.subidas()
        bd = {f[0]: f for f in (subidas[-1] if subidas else [])}
        bd.update(self.en_bd)
        return [(f[0], f[1], f[3], f[4], f[8], f[9], f[11], f[12], f[-2], f[-1], f[2])
                for f in sorted(bd.values(), key=lambda f: f[0]) if f[12] >= desde]


def _fila_bd(nombre, lon, lat, pp_1h, umbral_1h, pp_6h=None, medido_en=AHORA - timedelta(minutes=40),
             departamento="Cajamarca", provincia="CHOTA"):
    """Una fila de lluvia_senamhi como la guarda SQL_LLUVIA_SENAMHI (clave, fila)."""
    lec = su.LecturaUmbral(nombre=nombre, lat=lat, lon=lon, altitud_m=None, departamento=None,
                           provincia=provincia, distrito=None, cuenca=None, pp_1h=pp_1h, umbral_1h=umbral_1h,
                           pp_dia=None, umbral_6h=umbral_1h * 3, medido_en=medido_en)
    sumas = {} if pp_6h is None else {lec.clave: pp_6h}
    [fila] = tarea.filas([lec], {lec.clave: tarea.Pareja(cod=None, departamento=departamento)}, sumas)
    return lec.clave, fila


def _serie(cod, mm, hasta, horas=range(1, 6)):
    """
    Filas de lectura_lluvia de `cod`: mm (número, o función de k) en cada hora `hasta` - k, para k
    en `horas` (por defecto las 5 anteriores: la de `hasta` la pone la capa en la corrida).
    """
    return [(cod, hasta - timedelta(hours=k), mm(k) if callable(mm) else mm) for k in horas]


# Las claves de la evaluación cuando no se tocaron las alertas.
SIN_EVALUAR = {"evaluadas": None, "alertas": None, "alertas_6h": None, "dudosas": None}
DETALLE_COTAHUASI = ("En Cotahuasi (provincia de La Union) llovió 29.1 mm en las 6 horas que terminaron a las "
                     "18:00. SENAMHI usa 15 mm en 6 horas como referencia para esta estación. Es lo que midió "
                     "la estación, no un aviso oficial.")
LAS_18 = datetime(2026, 9, 22, 23, tzinfo=timezone.utc)   # 18:00 de Lima, la lectura de COTAHUASI
LAS_19 = datetime(2026, 9, 23, 0, tzinfo=timezone.utc)    # 19:00 de Lima


class _BaseTarea(unittest.TestCase):
    """Fuentes y BD simuladas (sin pruebas propias: las heredan las clases de abajo)."""

    def setUp(self):
        logging.disable(logging.ERROR)   # la tarea avisa de las fallas simuladas
        self.addCleanup(logging.disable, logging.NOTSET)

    def correr(self, capa=REAL, error_capa=None, visor=VISOR, error_visor=None, huella=PUNTOS,
               error_huella=None, latido=None, ahora=AHORA, migrada=True, en_bd=None,
               estaciones=ESTACIONES_REALES, serie=(), con_dia=True, deptos=("Cajamarca",)):
        conn = _Conexion(estaciones, latido, migrada=migrada, en_bd=en_bd, serie=serie, con_dia=con_dia)
        self.huellas_pedidas = 0

        @contextmanager
        def falso_conectar():
            yield conn

        def falso_lecturas(momento):
            if error_capa:
                raise error_capa
            return su.parse_geojson(capa, momento)

        def falsas_fechas():
            if error_visor:
                raise error_visor
            return su.parse_fechas_visor(visor)

        def falsa_huella():
            self.huellas_pedidas += 1
            if error_huella:
                raise error_huella
            return su.parse_huella(huella)

        self.excepcion = None
        with mock.patch.object(tarea, "conectar", falso_conectar), \
             mock.patch.object(tarea, "deptos_ingesta", lambda: list(deptos)), \
             mock.patch.object(su, "lecturas", falso_lecturas), \
             mock.patch.object(su, "fechas_lluvia_observada", falsas_fechas), \
             mock.patch.object(su, "huella_prec_1", falsa_huella):
            try:
                devuelto = tarea.actualizar(ahora)
            except Exception as e:
                self.excepcion, devuelto = e, None
        [(servicio, datos)] = conn.params(SQL_LATIDO)   # el latido se escribe siempre
        self.assertEqual(servicio, "lluvia_nacional")
        self.assertEqual(conn.params(tarea.SQL_LATIDO_PREVIO), [("lluvia_nacional",)])
        # el candado va primero, siempre, y una sola vez
        self.assertEqual(conn.registro[0][0], tarea.SQL_CANDADO)
        self.assertEqual(conn.sentencias().count(tarea.SQL_CANDADO), 1)
        resumen = json.loads(datos)
        if devuelto is not None:
            self.assertEqual(resumen, devuelto)
        return conn, resumen

    def assertAlertasSinTocar(self, conn, resumen):
        for sql in (tarea.SQL_HAY_ALERTA_LLUVIA, tarea.SQL_LLUVIA_VIGENTE, tarea.SQL_BORRAR_ALERTAS_LLUVIA,
                    tarea.SQL_ALERTA_LLUVIA):
            self.assertEqual(conn.params(sql), [], sql)
        self.assertEqual({k: resumen[k] for k in SIN_EVALUAR}, SIN_EVALUAR)

    def fila_de(self, conn, nombre):
        """La fila del upsert de lluvia_senamhi de la estación `nombre` (la única corrida)."""
        [filas] = conn.subidas()
        return next(f for f in filas if f[1] == nombre)


class TestTareaLluviaNacional(_BaseTarea):
    def test_corrida_normal(self):
        conn, resumen = self.correr()
        self.assertIsNone(self.excepcion)
        self.assertEqual(conn.params(tarea.SQL_LLUVIA_SENAMHI), [])    # con la columna pp_dia
        [filas] = conn.params(tarea.SQL_LLUVIA_SENAMHI_DIA)
        self.assertEqual(len(filas), 9)
        self.assertEqual(conn.params(tarea.SQL_PURGA), [(tarea.PURGA_DIAS,)])
        fila = next(f for f in filas if f[1] == "COTAHUASI")
        clave, nombre, cod, depto, prov, dist, cuenca, alt, pp1, u1, pp6, u6, medido, pp_dia, lon, lat = fila
        self.assertEqual((cod, depto, prov, alt), ("47280292", "Arequipa", "LA UNION", 2683.0))
        # los 29,1 mm de pp_acum son lo del día: van a pp_dia; sin su serie de 6 h, pp_6h queda nulo
        self.assertEqual((pp1, u1, pp6, u6, pp_dia), (0.0, 5.0, None, 15.0, 29.1))
        self.assertEqual((lon, lat), (-72.89331, -15.21134))    # ST_MakePoint(lon, lat)
        self.assertIsNotNone(medido.tzinfo)
        # sin serie, lo del día no da alerta de 6 h (el código anterior escribía COTAHUASI "29.1 mm en
        # 6 horas" frente a 15): ninguna estación pasa y se borran las de antes
        self.assertEqual(conn.params(tarea.SQL_ALERTA_LLUVIA), [])
        self.assertEqual(conn.params(tarea.SQL_BORRAR_ALERTAS_LLUVIA), [None])
        self.assertEqual(resumen, {
            # VON HUMBOLDT (01:00) y BAMBAMARCA H (14:00) pasan de 3 h
            "estaciones": 9, "vigentes": 7, "lloviendo": 3, "sobre_umbral": 0,
            "evaluadas": 7, "alertas": 0, "alertas_6h": 0, "dudosas": 0,
            "cajamarca": {"estaciones": 3, "vigentes": 2, "lloviendo": 0},
            "sin_pareja": 1, "hora": "2026-09-22T19:00:00-05:00", "con_6h": 0,
            # las 8 emparejadas van a la serie (RIO GRANDE GORE no tiene estación en la tabla)
            "serie": 8, "purgadas": 2, "purgadas_serie": 5,
            # sin latido anterior: se acepta la fecha del visor y se guarda la huella de sus datos
            "prec_1": "2026-09-21", "prec_1_ac07d": "2026-09-21", "prec_1_ac07d_desde": "2026-09-15",
            "prec_1_pendiente": None, "fechas_leidas_en": "2026-09-22T19:40:00-05:00",
            "prec_1_huella": su.parse_huella(PUNTOS),
            "atribucion": su.ATRIBUCION, "fallas": [], "avisos": [],
        })

    def test_sobre_umbral(self):
        capa = _coleccion(_punto("CHOTA GORE", -78.67588, -6.55405, pp=12.4, umbral=10),
                          _punto("CUTERVO GORE", -78.81339, -6.37914, pp=3, umbral=10),
                          # igual al umbral no lo supera: el mapa marca con > (lluviaAhora.js)
                          _punto("SANTA CRUZ", -78.94, -6.62, pp=10, umbral=10))
        conn, resumen = self.correr(capa=capa)
        self.assertEqual((resumen["lloviendo"], resumen["sobre_umbral"]), (3, 1))
        self.assertEqual(resumen["cajamarca"], {"estaciones": 3, "vigentes": 3, "lloviendo": 3})
        # una sola alerta, la misma que cuenta sobre_umbral (SANTA CRUZ, 10 = 10, no)
        [alertas] = conn.params(tarea.SQL_ALERTA_LLUVIA)
        [(referencia, zona, detalle, valor, umbral, ventana, *_)] = alertas
        self.assertEqual((referencia, zona, valor, umbral, ventana),
                         ("CHOTA GORE@-6.55405,-78.67588", "Cajamarca", 12.4, 10.0, 1))
        self.assertEqual(detalle, "En Chota GORE (provincia de P) llovió 12.4 mm en la hora que terminó a las "
                                  "19:00. SENAMHI usa 10 mm en una hora como referencia para esta estación. "
                                  "Es lo que midió la estación, no un aviso oficial.")
        self.assertEqual((resumen["evaluadas"], resumen["alertas"], resumen["alertas_6h"]), (3, 1, 0))
        self.assertEqual(resumen["alertas"], resumen["sobre_umbral"])
        # ninguna de las tres está en la tabla estacion: nada va a la serie
        self.assertEqual(conn.params(tarea.SQL_SERIE_HORA), [])
        self.assertEqual(resumen["serie"], 0)

    def test_sobre_umbral_con_decimales(self):
        lec = su.LecturaUmbral(nombre="X", lat=-7.1, lon=-78.5, altitud_m=None, departamento="CAJAMARCA",
                               provincia=None, distrito=None, cuenca=None, pp_1h=5.0, umbral_1h=5.0,
                               pp_dia=None, umbral_6h=None, medido_en=AHORA)
        parejas = {lec.clave: tarea.Pareja(cod=None, departamento="Cajamarca")}
        self.assertEqual(tarea.conteo([lec], parejas, AHORA)["sobre_umbral"], 0)
        lec.pp_1h = 5.1
        self.assertEqual(tarea.conteo([lec], parejas, AHORA)["sobre_umbral"], 1)
        lec.pp_1h, lec.umbral_1h = 5.1, None    # sin umbral no se cuenta
        self.assertEqual(tarea.conteo([lec], parejas, AHORA)["sobre_umbral"], 0)

    def test_capa_caida_no_toca_la_tabla_y_la_tarea_falla(self):
        conn, resumen = self.correr(error_capa=TimeoutError("timed out"))
        self.assertIsInstance(self.excepcion, RuntimeError)
        self.assertEqual(conn.subidas(), [])
        self.assertEqual(conn.params(tarea.SQL_PURGA), [])       # una fuente caída no borra nada
        self.assertEqual(conn.params(tarea.SQL_PURGA_SERIE), [])
        self.assertEqual(conn.params(tarea.SQL_SERIE_HORA), [])
        self.assertEqual(conn.params(tarea.SQL_ESTACIONES), [])
        self.assertEqual(resumen["fallas"], ["umbrales"])
        self.assertEqual(resumen["avisos"], ["umbrales: TimeoutError: timed out"])
        self.assertIsNone(resumen["estaciones"])
        self.assertEqual((resumen["serie"], resumen["purgadas_serie"], resumen["con_6h"]), (None, None, None))
        self.assertEqual(resumen["prec_1"], "2026-09-21")        # las fechas se leyeron igual
        self.assertAlertasSinTocar(conn, resumen)                # ni se borran las de lluvia

    def test_capa_vacia_es_falla(self):
        conn, resumen = self.correr(capa=_coleccion())
        self.assertIsInstance(self.excepcion, RuntimeError)
        self.assertEqual(conn.params(tarea.SQL_PURGA), [])
        self.assertEqual(conn.params(tarea.SQL_PURGA_SERIE), [])
        self.assertEqual(resumen["fallas"], ["umbrales"])
        self.assertAlertasSinTocar(conn, resumen)

    def test_capa_vacia_de_medianoche_no_es_falla(self):
        # La capa solo trae lecturas del día: a las 00:00 de Lima se vacía hasta que llegan las de esa hora. Ni
        # falla (el semáforo salía 'degradado' media hora cada noche) ni se toca lo guardado.
        for hora, minuto in ((5, 0), (5, 30), (5, 59)):    # 00:00, 00:30 y 00:59 de Lima
            ahora = AHORA.replace(hour=hora, minute=minuto)
            with self.subTest(ahora=ahora):
                conn, resumen = self.correr(capa=_coleccion(), ahora=ahora)
                self.assertIsNone(self.excepcion)
                self.assertNotIn("umbrales", resumen["fallas"])
                self.assertIn(tarea.AVISO_CAPA_VACIADA, resumen["avisos"])
                self.assertIsNone(resumen["estaciones"])
                self.assertEqual((conn.subidas(), conn.params(tarea.SQL_PURGA)), ([], []))
                self.assertAlertasSinTocar(conn, resumen)
        for hora, minuto in ((4, 59), (6, 0)):             # 23:59 y 01:00: vacía es una falla
            conn, resumen = self.correr(capa=_coleccion(), ahora=AHORA.replace(hour=hora, minute=minuto))
            self.assertIsInstance(self.excepcion, RuntimeError)
            self.assertEqual(resumen["fallas"], ["umbrales"])

    def test_a_medianoche_una_capa_ilegible_si_es_falla(self):
        # trajo un punto, pero sin nombre: no está vacía, cambió de formato
        roto = json.dumps({"type": "FeatureCollection", "features": [
            {"type": "Feature", "geometry": {"type": "Point", "coordinates": [-78.5, -7.1]}, "properties": {}}]})
        _, resumen = self.correr(capa=roto, ahora=AHORA.replace(hour=5, minute=10))
        self.assertIsInstance(self.excepcion, RuntimeError)
        self.assertEqual(resumen["fallas"], ["umbrales"])
        _, resumen = self.correr(error_capa=TimeoutError("timed out"), ahora=AHORA.replace(hour=5, minute=10))
        self.assertEqual(resumen["fallas"], ["umbrales"])

    def test_visor_caido_sigue_con_la_capa(self):
        conn, resumen = self.correr(error_visor=ValueError("No se encontró la fecha de prec_1"))
        self.assertIsNone(self.excepcion)
        self.assertEqual(len(conn.subidas()[0]), 9)
        # sin latido anterior no hay fecha que conservar
        self.assertEqual((resumen["prec_1"], resumen["prec_1_ac07d"], resumen["fechas_leidas_en"]), (None, None, None))
        self.assertEqual(resumen["fallas"], ["fechas"])
        self.assertEqual(resumen["avisos"], ["fechas: ValueError: No se encontró la fecha de prec_1"])
        self.assertEqual(self.huellas_pedidas, 1)   # aun sin fecha del visor dice si la capa cambió

    def test_visor_caido_conserva_las_fechas_del_latido_anterior(self):
        _, resumen = self.correr(error_visor=TimeoutError("timed out"), latido=PREVIO_21)
        self.assertIsNone(self.excepcion)
        self.assertEqual({k: resumen[k] for k in tarea.CAMPOS_FECHAS},
                         {k: PREVIO_21[k] for k in tarea.CAMPOS_FECHAS})
        self.assertEqual(resumen["fechas_leidas_en"], "2026-09-22T19:10:00-05:00")   # de cuándo son
        self.assertIsNone(resumen["prec_1_pendiente"])
        self.assertEqual(resumen["fallas"], ["fechas"])
        self.assertEqual(resumen["avisos"], ["fechas: TimeoutError: timed out"])

    def test_huella_caida_es_falla_de_fechas(self):
        _, resumen = self.correr(error_huella=TimeoutError("timed out"), latido=PREVIO_21)
        self.assertIsNone(self.excepcion)
        self.assertEqual(resumen["fallas"], ["fechas"])
        self.assertEqual(resumen["avisos"], ["fechas: huella de prec_1_all_points: TimeoutError: timed out"])
        # la fecha no avanzó: se acepta y queda la huella anterior
        self.assertEqual((resumen["prec_1"], resumen["prec_1_huella"], resumen["fechas_leidas_en"]),
                         ("2026-09-21", "huella-del-21", "2026-09-22T19:40:00-05:00"))

    def test_de_madrugada_se_mantiene_el_dia_anterior_hasta_que_cambien_los_datos(self):
        # 22-09 a las 03:00 y a las 09:00 en Lima; el visor ya dice 21 las dos veces
        previo = {**PREVIO_20, "prec_1_huella": su.parse_huella(PUNTOS)}
        capa = _coleccion(_punto("BAMBAMARCA GORE", -78.52363, -6.67996, hora="02:00:00"))
        _, resumen = self.correr(capa=capa, latido=previo, ahora=_lima(22, 3))
        self.assertIsNone(self.excepcion)
        self.assertEqual((resumen["prec_1"], resumen["prec_1_ac07d"], resumen["prec_1_ac07d_desde"]),
                         ("2026-09-20", "2026-09-20", "2026-09-14"))
        self.assertEqual(resumen["prec_1_pendiente"], "2026-09-21")
        self.assertEqual(resumen["fechas_leidas_en"], previo["fechas_leidas_en"])
        self.assertEqual(resumen["fallas"], [])   # es lo normal cada madrugada: aviso, no falla
        self.assertEqual(len(resumen["avisos"]), 1)
        self.assertTrue(resumen["avisos"][0].startswith("fechas: el visor ya anuncia el 2026-09-21"))

        procesado = PUNTOS.replace(b'"prec":59.3', b'"prec":12.0')
        capa = _coleccion(_punto("BAMBAMARCA GORE", -78.52363, -6.67996, hora="08:00:00"))
        _, resumen = self.correr(capa=capa, huella=procesado, latido=resumen, ahora=_lima(22, 9))
        self.assertEqual((resumen["prec_1"], resumen["prec_1_ac07d_desde"], resumen["prec_1_pendiente"]),
                         ("2026-09-21", "2026-09-15", None))
        self.assertEqual(resumen["prec_1_huella"], su.parse_huella(procesado))
        self.assertEqual(resumen["avisos"], [])

    def test_lluvia_observada_desactualizada(self):
        # 24-09 a las 19:40 y el visor sigue en el 21 (sin latido anterior se acepta)
        capa = _coleccion(_punto("BAMBAMARCA GORE", -78.52363, -6.67996, fecha="24/09/2026"))
        _, resumen = self.correr(capa=capa, ahora=AHORA + timedelta(days=2))
        self.assertIsNone(self.excepcion)
        self.assertEqual(resumen["avisos"],
                         ["fechas: SENAMHI no ha actualizado la lluvia observada (prec_1 es del 2026-09-21)"])

    def test_capa_con_todo_viejo_es_falla(self):
        # la capa responde, pero su dato más nuevo es de hace 25 h
        conn, resumen = self.correr(ahora=AHORA + timedelta(days=1))
        self.assertIsInstance(self.excepcion, RuntimeError)
        self.assertEqual(len(conn.subidas()[0]), 9)   # se guarda igual
        self.assertEqual(resumen["vigentes"], 0)
        self.assertEqual(resumen["fallas"], ["umbrales"])
        self.assertIn("umbrales: ninguna estación tiene dato de las últimas 3 h", resumen["avisos"])
        self.assertAlertasSinTocar(conn, resumen)

    def test_menos_de_la_mitad_vigentes_es_aviso(self):
        capa = _coleccion(_punto("A", -78.5, -7.1), _punto("B", -78.4, -7.1, hora="10:00:00"),
                          _punto("C", -78.3, -7.1, hora="11:00:00"))
        _, resumen = self.correr(capa=capa)
        self.assertIsNone(self.excepcion)
        self.assertEqual(resumen["fallas"], [])
        self.assertEqual(resumen["avisos"], ["umbrales: solo 1 de 3 estaciones tienen dato de las últimas 3 h"])
        # la mitad justa no avisa
        _, resumen = self.correr(capa=_coleccion(_punto("A", -78.5, -7.1), _punto("B", -78.4, -7.1, hora="10:00:00")))
        self.assertEqual(resumen["avisos"], [])

    def test_avisos_se_recortan(self):
        capa = _coleccion(_punto("BUENA", -78.5, -7.1),
                          *[_punto(f"MALA {i}", -78.5, -7.1, fecha="x") for i in range(30)])
        _, resumen = self.correr(capa=capa)
        self.assertEqual(len(resumen["avisos"]), tarea.MAX_AVISOS + 1)
        self.assertEqual(resumen["avisos"][-1], "... y 10 avisos más")

    def test_punto_repetido_queda_el_mas_reciente(self):
        capa = _coleccion(_punto("X", -78.5, -7.1, hora="18:00:00", pp=1),
                          _punto("X", -78.5, -7.1, hora="19:00:00", pp=2))
        conn, _ = self.correr(capa=capa)
        [filas] = conn.subidas()
        self.assertEqual([f[8] for f in filas], [2.0])

    def test_sql_no_retrocede_ni_borra_lo_que_no_vino(self):
        for sql in (tarea.SQL_LLUVIA_SENAMHI, tarea.SQL_LLUVIA_SENAMHI_DIA):
            self.assertIn("where excluded.medido_en >= lluvia_senamhi.medido_en", sql)
            self.assertIn("on conflict (clave)", sql)
        self.assertIn("ts_captura < now()", tarea.SQL_PURGA)


class TestSerieHoraria(_BaseTarea):
    """La hora de cada estación de la capa va a lectura_lluvia: la serie con la que se suman las 6 h."""

    def test_sql_completa_sin_pisar(self):
        self.assertEqual(tarea.SQL_SERIE_HORA,
                         "insert into lectura_lluvia (cod,ts,medido_en,precip_mm,temp_c) values (%s,%s,%s,%s,null) "
                         "on conflict (cod,ts) do update set precip_mm=excluded.precip_mm "
                         "where lectura_lluvia.precip_mm is null")

    @unittest.skipIf(sqlite3.sqlite_version_info < (3, 24), "sqlite sin upsert (on conflict ... do update)")
    def test_regla_de_conflicto_con_la_sentencia_de_verdad(self):
        # sqlite entiende el mismo upsert: la fila de la ingesta con lluvia no se toca; la que no tenía
        # lluvia se completa sin tocar su hora ni su temperatura; la que no existía se crea sin temperatura
        bd = sqlite3.connect(":memory:")
        self.addCleanup(bd.close)
        bd.execute("create table lectura_lluvia (id integer primary key, cod text, ts text not null, "
                   "medido_en text, precip_mm real, temp_c real, unique (cod, ts))")
        bd.executemany("insert into lectura_lluvia (cod, ts, medido_en, precip_mm, temp_c) values (?,?,?,?,?)",
                       [("472680EE", "2026/09/22 - 19", "ingesta", 2.5, 14.0),
                        ("4726D092", "2026/09/22 - 19", "ingesta", None, 13.0)])
        cur = bd.executemany(tarea.SQL_SERIE_HORA.replace("%s", "?"),
                             [("472680EE", "2026/09/22 - 19", "capa", 9.9),
                              ("4726D092", "2026/09/22 - 19", "capa", 1.2),
                              ("47280292", "2026/09/22 - 18", "capa", 0.0)])
        self.assertEqual(cur.rowcount, 2)   # la que ya tenía lluvia no cuenta
        self.assertEqual(bd.execute("select cod, ts, medido_en, precip_mm, temp_c from lectura_lluvia "
                                    "order by cod").fetchall(),
                         [("472680EE", "2026/09/22 - 19", "ingesta", 2.5, 14.0),
                          ("4726D092", "2026/09/22 - 19", "ingesta", 1.2, 13.0),
                          ("47280292", "2026/09/22 - 18", "capa", 0.0, None)])

    def test_filas_de_la_corrida(self):
        conn, resumen = self.correr()
        [horas] = conn.params(tarea.SQL_SERIE_HORA)
        # solo las emparejadas (RIO GRANDE GORE no), en orden de (cod, ts) y con la clave de la ingesta
        # ('AAAA/MM/DD - HH' en hora de Perú); las atrasadas también: su hora sirve igual
        self.assertEqual([(cod, ts, mm) for cod, ts, _, mm in horas], [
            ("4721AAE4", "2026/09/22 - 19", 0.0),   # AYMAÑA
            ("472680EE", "2026/09/22 - 19", 0.0),   # BAMBAMARCA GORE
            ("4726D092", "2026/09/22 - 14", 0.0),   # BAMBAMARCA H GORE
            ("47280292", "2026/09/22 - 18", 0.0),   # COTAHUASI
            ("472AC278", "2026/09/22 - 01", 0.0),   # VON HUMBOLDT, trabada desde la 01:00
            ("472D9030", "2026/09/22 - 19", 0.9),   # MARCAPOMACOCHA
            ("472F00A6", "2026/09/22 - 18", 1.0),   # CABO INGA M
            ("47E01126", "2026/09/22 - 18", 0.9),   # CABO INGA H
        ])
        self.assertEqual(horas[0][2], LAS_19)
        self.assertEqual(resumen["serie"], 8)
        # la hora se escribe antes de sumar las 6 h y antes del upsert de lluvia_senamhi
        s = conn.sentencias()
        self.assertLess(s.index(tarea.SQL_SERIE_HORA), s.index(tarea.SQL_SERIE_LLUVIA))
        self.assertLess(s.index(tarea.SQL_SERIE_LLUVIA), s.index(tarea.SQL_LLUVIA_SENAMHI_DIA))

    def test_lo_que_ya_guardo_la_ingesta_no_se_pisa_ni_se_cuenta(self):
        # la ingesta ya guardó BAMBAMARCA GORE a las 19:00 con 2.5 mm; la capa dice 0
        conn, resumen = self.correr(serie=[("472680EE", LAS_19, 2.5)])
        self.assertEqual(resumen["serie"], 7)
        self.assertEqual(conn.lluvia[("472680EE", "2026/09/22 - 19")], (LAS_19, 2.5, 15.0))

    def test_que_no_va_a_la_serie(self):
        en_punto = datetime(2026, 9, 22, 19, tzinfo=HORA_PERU)

        def lec(nombre, pp, medido):
            return su.LecturaUmbral(nombre=nombre, lat=-7.1, lon=-78.5, altitud_m=None, departamento="CAJAMARCA",
                                    provincia=None, distrito=None, cuenca=None, pp_1h=pp, umbral_1h=5.0,
                                    pp_dia=pp, umbral_6h=15.0, medido_en=medido)

        lecturas = [lec("A", 1.5, en_punto), lec("B", None, en_punto),          # sin lluvia de la hora
                    lec("C", 2.0, en_punto.replace(minute=30)),                 # fuera de la hora en punto
                    lec("D", 0.0, en_punto - timedelta(days=31)),               # se purgaría enseguida
                    lec("E", 0.0, en_punto - timedelta(days=30, hours=23)),
                    lec("F", 3.0, en_punto)]                                    # sin estación en la tabla
        parejas = {x.clave: tarea.Pareja(cod=None if x.nombre == "F" else "X" + x.nombre, departamento="Cajamarca")
                   for x in lecturas}
        self.assertEqual(tarea.filas_serie(lecturas, parejas, AHORA),
                         [("XA", "2026/09/22 - 19", en_punto, 1.5),
                          ("XE", "2026/08/22 - 20", en_punto - timedelta(days=30, hours=23), 0.0)])

    def test_clave_de_la_hora_en_hora_de_peru(self):
        # la misma clave ts que la ingesta (senamhi.clave_ts); pasada la medianoche UTC sigue siendo el día
        # anterior en Lima
        lecturas = [su.LecturaUmbral(nombre=n, lat=-7.1, lon=-78.5, altitud_m=None, departamento="CAJAMARCA",
                                     provincia=None, distrito=None, cuenca=None, pp_1h=0.0, umbral_1h=5.0,
                                     pp_dia=0.0, umbral_6h=15.0, medido_en=datetime(2026, 12, 19, h, tzinfo=timezone.utc))
                    for n, h in (("A", 4), ("B", 5))]
        parejas = {x.clave: tarea.Pareja(cod="X" + x.nombre, departamento="Cajamarca") for x in lecturas}
        filas = tarea.filas_serie(lecturas, parejas, datetime(2026, 12, 19, 6, tzinfo=timezone.utc))
        self.assertEqual([f[1] for f in filas], ["2026/12/18 - 23", "2026/12/19 - 00"])
        self.assertEqual([f[1] for f in filas], [clave_ts(f[2]) for f in filas])


class TestLluviaDe6Horas(_BaseTarea):
    """La lluvia de 6 h es solo la suma completa de la serie guardada; lo del día (pp_acum), nunca."""

    def _serie_cota(self, horas=range(1, 6)):
        # como el 22-09-2026, cuando pp_acum todavía era de 6 h: 29.1 mm en las 6 horas que terminan a las
        # 18:00, todo a las 15:00 (la de las 18:00, 0 mm, la pone la capa en la corrida)
        return _serie("47280292", lambda k: 29.1 if k == 3 else 0.0, LAS_18, horas)

    def test_con_la_serie_completa_hay_alerta_de_6_horas(self):
        conn, resumen = self.correr(serie=self._serie_cota())
        [alertas] = conn.params(tarea.SQL_ALERTA_LLUVIA)
        self.assertEqual(alertas, [("COTAHUASI@-15.21134,-72.89331", "Arequipa", DETALLE_COTAHUASI,
                                    29.1, 15.0, 6, LAS_18, -72.89331, -15.21134)])
        fila = self.fila_de(conn, "COTAHUASI")
        self.assertEqual((fila[10], fila[13]), (29.1, 29.1))   # pp_6h (la suma) y pp_dia (lo del día)
        self.assertEqual((resumen["alertas"], resumen["alertas_6h"], resumen["con_6h"], resumen["dudosas"]),
                         (1, 1, 1, 0))

    def test_con_un_hueco_no_hay_lluvia_de_6_horas(self):
        # falta la de las 16:00: la suma se quedaría corta, y lo del día (29.1 mm) no la reemplaza
        conn, resumen = self.correr(serie=self._serie_cota(horas=(1, 3, 4, 5)))
        self.assertEqual(conn.params(tarea.SQL_ALERTA_LLUVIA), [])
        self.assertIsNone(self.fila_de(conn, "COTAHUASI")[10])
        self.assertEqual((resumen["alertas"], resumen["con_6h"], resumen["dudosas"], resumen["avisos"]),
                         (0, 0, 0, []))
        # una hora que falta antes de esas 6 no importa
        conn, resumen = self.correr(serie=self._serie_cota() + _serie("47280292", 7.0, LAS_18, (7, 8)))
        self.assertEqual((resumen["alertas_6h"], self.fila_de(conn, "COTAHUASI")[10]), (1, 29.1))

    def test_lo_del_dia_nunca_es_lluvia_de_6_horas(self):
        # SAN JUAN DE LURIGANCHO el 18-12-2026: 89.7 mm en pp_acum, 0 en la hora y referencia 3. Sin su serie
        # no hay suma: ni alerta ni lectura dudosa, y pp_6h queda nulo (pp_dia guarda los 89.7)
        capa = _coleccion(_punto_lima(*_SJL, pp_acum=89.7))
        conn, resumen = self.correr(capa=capa, estaciones=[])
        self.assertEqual(conn.params(tarea.SQL_ALERTA_LLUVIA), [])
        [[fila]] = conn.subidas()
        self.assertEqual((fila[8], fila[10], fila[11], fila[13]), (0.0, None, 3.0, 89.7))
        self.assertEqual((resumen["evaluadas"], resumen["alertas"], resumen["dudosas"], resumen["avisos"]),
                         (1, 0, 0, []))
        # con su serie completa (0 mm en cada hora) tampoco: su lluvia de 6 h es 0
        conn, resumen = self.correr(capa=capa, estaciones=_ESTACIONES_LIMA, serie=_serie("LIMA0", 0.0, LAS_19))
        self.assertEqual(conn.params(tarea.SQL_ALERTA_LLUVIA), [])
        self.assertEqual(self.fila_de(conn, _SJL[0])[10], 0.0)
        self.assertEqual((resumen["alertas"], resumen["con_6h"], resumen["dudosas"]), (0, 1, 0))

    def test_la_columna_pp_6h_guardada_no_decide(self):
        # una corrida del código anterior dejó en pp_6h los 89.7 mm del día de una estación que esta vez no
        # vino (sigue vigente): no da alerta de 6 h
        clave, fila = _fila_bd(*_SJL, pp_1h=0.0, umbral_1h=1.0, pp_6h=89.7, departamento="Lima", provincia="LIMA")
        conn, resumen = self.correr(en_bd={clave: fila})
        self.assertEqual(conn.params(tarea.SQL_ALERTA_LLUVIA), [])
        self.assertEqual((resumen["evaluadas"], resumen["alertas"]), (8, 0))
        self.assertNotIn("pp_6h", tarea.SQL_LLUVIA_VIGENTE)

    def test_sin_la_columna_pp_dia(self):
        # el worker salió antes que la migración 20261219020000_lluvia_dia: todo igual, sin pp_dia
        conn, resumen = self.correr(con_dia=False, serie=self._serie_cota())
        self.assertEqual(conn.params(tarea.SQL_LLUVIA_SENAMHI_DIA), [])
        [filas] = conn.params(tarea.SQL_LLUVIA_SENAMHI)
        self.assertEqual({len(f) for f in filas}, {15})
        self.assertEqual(next(f for f in filas if f[1] == "COTAHUASI")[10], 29.1)   # la suma de 6 h sí
        self.assertEqual(conn.sentencias().count(tarea.SQL_HAY_PP_DIA), 1)          # una vez por corrida
        self.assertEqual(resumen["avisos"], [tarea.AVISO_SIN_PP_DIA])
        self.assertEqual(resumen["fallas"], [])
        self.assertEqual((resumen["alertas"], resumen["alertas_6h"]), (1, 1))      # las alertas, igual

    def test_sql_con_y_sin_pp_dia(self):
        self.assertEqual(tarea.SQL_LLUVIA_SENAMHI.count("%s"), 15)
        self.assertEqual(tarea.SQL_LLUVIA_SENAMHI_DIA.count("%s"), 16)
        self.assertNotIn("pp_dia", tarea.SQL_LLUVIA_SENAMHI)
        self.assertIn("pp_6h,umbral_6h,medido_en,pp_dia,geom", tarea.SQL_LLUVIA_SENAMHI_DIA)
        self.assertIn("pp_dia=excluded.pp_dia", tarea.SQL_LLUVIA_SENAMHI_DIA)
        self.assertIn("table_name = 'lluvia_senamhi' and column_name = 'pp_dia'", tarea.SQL_HAY_PP_DIA)
        # la fila lleva pp_dia antes del punto (lon, lat), como la sentencia
        lec = su.parse_geojson(REAL, AHORA)[0][2]   # COTAHUASI
        parejas = {lec.clave: tarea.Pareja(cod="47280292", departamento="Arequipa")}
        con, sin = tarea.filas([lec], parejas, {}, True)[0], tarea.filas([lec], parejas, {})[0]
        self.assertEqual(con[13:], (29.1, -72.89331, -15.21134))
        self.assertEqual(sin[13:], (-72.89331, -15.21134))
        self.assertIsNone(con[10])

    def test_textos(self):
        # TOCACHE pasa por la hora (8 mm frente a 5) y lleva 31 mm en el día: sin su serie de 6 h el texto
        # habla solo de la hora; con la serie completa (5 horas de 3 mm y las 8 de la capa: 23 mm) nombra
        # las 6 horas. Lo del día no aparece nunca.
        capa = _coleccion(_punto("TOCACHE", -76.51, -8.18, pp=8, umbral=5, pp_acum=31, departamento="SAN MARTIN"))
        propia = EstacionRef("4720TOC0", "TOCACHE", "M", "AUTOMATICA", "San Martín", -8.18, -76.51)
        detalles = []
        for serie in ((), _serie("4720TOC0", 3.0, LAS_19)):
            conn, resumen = self.correr(capa=capa, estaciones=[propia], serie=serie)
            [[fila]] = conn.params(tarea.SQL_ALERTA_LLUVIA)
            self.assertEqual((fila[3], fila[5]), (8.0, 1))
            self.assertEqual((resumen["alertas"], resumen["alertas_6h"], resumen["dudosas"]), (1, 0, 0))
            detalles.append(fila[2])
        self.assertEqual(detalles, [
            "En Tocache (provincia de P) llovió 8 mm en la hora que terminó a las 19:00. SENAMHI usa 5 mm en "
            "una hora como referencia para esta estación. Es lo que midió la estación, no un aviso oficial.",
            "En Tocache (provincia de P) llovió 8 mm en la hora que terminó a las 19:00 y 23 mm en las 6 horas "
            "que terminaron a esa hora. SENAMHI usa 5 mm en una hora y 15 mm en 6 horas como referencia para "
            "esta estación. Es lo que midió la estación, no un aviso oficial."])
        self.assertNotIn("31", "".join(detalles))

    def test_suma_de_la_serie(self):
        serie = {LAS_19 - timedelta(hours=k): float(k) for k in range(6)}
        self.assertEqual(tarea.suma_serie(serie, LAS_19), 15.0)
        del serie[LAS_19 - timedelta(hours=5)]
        self.assertIsNone(tarea.suma_serie(serie, LAS_19))
        # las horas del mismo día de una ventana que cruza la medianoche de Lima (la de las 02:00 del 23)
        dos = datetime(2026, 9, 23, 2, tzinfo=HORA_PERU)
        serie = {dos - timedelta(hours=k): 1.0 for k in range(6)}
        self.assertEqual(tarea.del_dia(serie, dos), (3.0, datetime(2026, 9, 23, 0, tzinfo=HORA_PERU)))
        self.assertEqual(tarea.del_dia(serie, dos - timedelta(hours=2)), (1.0, dos - timedelta(hours=2)))
        self.assertEqual(tarea.del_dia(serie, LAS_19), (0.0, LAS_19 - timedelta(hours=5)))


class TestPurgaSerie(_BaseTarea):
    """Lo que solo esta tarea escribe en lectura_lluvia no crece sin fin; la serie de la ingesta no se toca."""

    def test_sql(self):
        sql = tarea.SQL_PURGA_SERIE
        self.assertTrue(sql.startswith("delete from lectura_lluvia l using estacion e where e.cod = l.cod "), sql)
        self.assertIn(" l.temp_c is null ", sql)   # la ingesta guarda la temperatura; esta tarea nunca
        self.assertIn("l.medido_en < now() - make_interval(days => %s)", sql)
        # las que baja la ingesta (recolectar._lluvia: automáticas de tipo M de SIMPAC_LLUVIA_DEPTS) quedan
        # fuera; si a una estación le falta el dato, no es de la ingesta
        self.assertTrue(sql.endswith("and not coalesce(e.departamento = any(%s) and e.tipo = 'M' "
                                     "and e.estado = 'AUTOMATICA', false)"), sql)
        self.assertEqual(sql.count("%s"), 2)
        self.assertEqual(tarea.PURGA_SERIE_DIAS, 31)   # el histórico de la web muestra hasta 30 días

    def test_corre_con_la_capa_y_se_cuenta(self):
        conn, resumen = self.correr(deptos=("Cajamarca", "La Libertad"))
        self.assertEqual(conn.params(tarea.SQL_PURGA_SERIE), [(31, ["Cajamarca", "La Libertad"])])
        self.assertEqual(resumen["purgadas_serie"], 5)
        s = conn.sentencias()
        self.assertLess(s.index(tarea.SQL_LLUVIA_SENAMHI_DIA), s.index(tarea.SQL_PURGA_SERIE))
        self.assertLess(s.index(tarea.SQL_PURGA_SERIE), s.index(tarea.SQL_LLUVIA_VIGENTE))

    def test_departamentos_de_la_ingesta(self):
        # los mismos nombres que guardar.py pone en estacion.departamento
        self.addCleanup(config.ajustes.cache_clear)
        for texto, esperado in (("cajamarca", ["Cajamarca"]), ("San Martín, la-libertad", ["La Libertad", "San Martín"]),
                                ("", [])):
            config.ajustes.cache_clear()
            with mock.patch.dict(os.environ, {"SIMPAC_LLUVIA_DEPTS": texto}):
                self.assertEqual(tarea.deptos_ingesta(), esperado, texto)


@unittest.skipUnless(SUPABASE.is_dir(), "sin la carpeta supabase/")
class TestMigracionLluviaDia(unittest.TestCase):
    """supabase/migrations/20261219020000_lluvia_dia.sql: pp_dia aparte, y la vista con todo lo de antes."""

    def setUp(self):
        self.sql = (SUPABASE / "migrations" / "20261219020000_lluvia_dia.sql").read_text(encoding="utf-8")
        self.original = (SUPABASE / "migrations" / "20260923012412_lluvia_senamhi_nacional.sql").read_text(
            encoding="utf-8")

    def _columnas_vista(self, sql):
        m = re.search(r"view public\.lluvia_senamhi_actual with \(security_invoker = true\) as\s+select (.*?)\s+"
                      r"from public\.lluvia_senamhi\s+where medido_en >= now\(\) - interval '3 hours';", sql, re.S)
        self.assertIsNotNone(m)
        return [c.strip() for c in m.group(1).split(",")]

    def test_columna_nueva_idempotente_y_sin_borrar_nada(self):
        self.assertIn("alter table public.lluvia_senamhi add column if not exists pp_dia double precision "
                      "check (pp_dia >= 0);", self.sql)
        codigo = "\n".join(linea for linea in self.sql.splitlines() if not linea.startswith("--"))
        codigo = re.sub(r"'[^']*'", "''", codigo)
        self.assertNotRegex(codigo.lower(), r"\b(drop|truncate|delete|update|insert)\b")

    def test_vista_agrega_pp_dia_al_final_y_conserva_security_invoker(self):
        self.assertEqual(self._columnas_vista(self.sql), self._columnas_vista(self.original) + ["pp_dia"])
        self.assertIn("create or replace view public.lluvia_senamhi_actual with (security_invoker = true) as",
                      self.sql)
        self.assertIn("grant select on public.lluvia_senamhi_actual to anon, authenticated;", self.sql)

    def test_la_tarea_mira_la_misma_columna(self):
        self.assertIn("column_name = 'pp_dia'", tarea.SQL_HAY_PP_DIA)
        self.assertIn("20261219020000_lluvia_dia", tarea.AVISO_SIN_PP_DIA)


class TestAlertasLluviaNacional(_BaseTarea):
    """Alertas de lluvia (tipo 'lluvia'): las escribe solo esta tarea, desde la BD."""

    def test_candado_primero(self):
        # beat + corrida suelta: el candado va antes que todo, también con la capa caída
        for kwargs in ({}, {"error_capa": TimeoutError("timed out")}):
            conn, _ = self.correr(**kwargs)
            self.assertEqual(conn.registro[0], (tarea.SQL_CANDADO, None), kwargs)
        self.assertEqual(tarea.SQL_CANDADO, "select pg_advisory_xact_lock(hashtext('lluvia_nacional'))")

    def test_reemplazo_despues_del_upsert(self):
        capa = _coleccion(_punto("CHOTA GORE", -78.67588, -6.55405, pp=12.4, umbral=10))
        conn, _ = self.correr(capa=capa)
        pasos = (tarea.SQL_LLUVIA_SENAMHI_DIA, tarea.SQL_LLUVIA_VIGENTE, tarea.SQL_BORRAR_ALERTAS_LLUVIA,
                 tarea.SQL_ALERTA_LLUVIA)
        self.assertEqual([s for s in conn.sentencias() if s in pasos], list(pasos))
        self.assertEqual(conn.sentencias()[-1], SQL_LATIDO)
        # vigentes = medido_en de las últimas 3 h respecto de la corrida
        [(desde,)] = conn.params(tarea.SQL_LLUVIA_VIGENTE)
        self.assertEqual(desde, AHORA - timedelta(hours=3))

    def test_estacion_trabada_no_alerta(self):
        # VON HUMBOLDT sigue en la capa con su lectura de la 01:00: 5 mm frente a 1
        capa = _coleccion(_punto("VON HUMBOLDT", -76.93931, -12.08221, pp=5, umbral=1, hora="01:00:00",
                                 departamento="LIMA"),
                          _punto("BAMBAMARCA GORE", -78.52363, -6.67996))
        conn, resumen = self.correr(capa=capa)
        self.assertEqual(conn.params(tarea.SQL_ALERTA_LLUVIA), [])
        self.assertEqual(conn.params(tarea.SQL_BORRAR_ALERTAS_LLUVIA), [None])   # ninguna pasa: se van
        self.assertEqual((resumen["evaluadas"], resumen["alertas"], resumen["alertas_6h"]), (1, 0, 0))

    def test_bd_mas_nueva_manda(self):
        # la capa trae CHOTA GORE vieja (18:00) sobre la referencia; la BD ya tiene las 19:00 sin lluvia
        capa = _coleccion(_punto("CHOTA GORE", -78.67588, -6.55405, pp=12.4, umbral=10, hora="18:00:00"))
        clave, fila = _fila_bd("CHOTA GORE", -78.67588, -6.55405, pp_1h=0.0, umbral_1h=10.0, medido_en=LAS_19)
        conn, resumen = self.correr(capa=capa, en_bd={clave: fila})
        self.assertEqual(conn.params(tarea.SQL_ALERTA_LLUVIA), [])
        self.assertEqual((resumen["evaluadas"], resumen["alertas"]), (1, 0))
        self.assertEqual(resumen["sobre_umbral"], 1)   # el conteo del lote solo mira la capa

    def test_estacion_ausente_conserva_su_alerta(self):
        # CHOTA GORE no vino en esta corrida, pero su lectura de las 19:00 sigue vigente en la BD
        clave, fila = _fila_bd("CHOTA GORE", -78.67588, -6.55405, pp_1h=12.4, umbral_1h=10.0)
        conn, resumen = self.correr(en_bd={clave: fila})
        [alertas] = conn.params(tarea.SQL_ALERTA_LLUVIA)
        self.assertEqual([(a[0], a[5]) for a in alertas], [(clave, 1)])
        self.assertEqual((resumen["evaluadas"], resumen["alertas"], resumen["alertas_6h"]), (8, 1, 0))

    def test_sin_evaluables_no_toca(self):
        # sin referencia (o con 0) no se sabe si "no pasa ninguna": se quedan las que había
        capa = _coleccion(_punto("A", -78.5, -7.1, pp=30, umbral=None), _punto("B", -78.4, -7.1, pp=2, umbral=None),
                          _punto("C", -78.3, -7.1, pp=3, umbral=0))
        conn, resumen = self.correr(capa=capa)
        self.assertIsNone(self.excepcion)
        self.assertEqual(conn.params(tarea.SQL_LLUVIA_VIGENTE), [(AHORA - timedelta(hours=3),)])
        self.assertEqual(conn.params(tarea.SQL_BORRAR_ALERTAS_LLUVIA), [])
        self.assertEqual(conn.params(tarea.SQL_ALERTA_LLUVIA), [])
        self.assertEqual((resumen["evaluadas"], resumen["alertas"], resumen["alertas_6h"]), (0, None, None))
        self.assertEqual(resumen["avisos"], [tarea.AVISO_SIN_EVALUABLES])
        self.assertEqual(resumen["fallas"], [])

    def test_migracion_pendiente(self):
        # el worker salió antes que la migración: lluvia_senamhi, la serie y el latido se guardan igual
        conn, resumen = self.correr(migrada=False)
        self.assertIsNone(self.excepcion)
        self.assertEqual(len(conn.subidas()[0]), 9)
        self.assertEqual(len(conn.params(tarea.SQL_SERIE_HORA)[0]), 8)
        self.assertEqual(conn.params(tarea.SQL_HAY_ALERTA_LLUVIA), [None])
        for sql in (tarea.SQL_LLUVIA_VIGENTE, tarea.SQL_BORRAR_ALERTAS_LLUVIA, tarea.SQL_ALERTA_LLUVIA):
            self.assertEqual(conn.params(sql), [], sql)
        self.assertEqual({k: resumen[k] for k in SIN_EVALUAR}, SIN_EVALUAR)
        self.assertEqual(resumen["avisos"], [tarea.AVISO_SIN_MIGRACION])
        self.assertEqual(resumen["fallas"], [])

    def test_zona_canonica_y_referencia_clave(self):
        # la capa escribe 'SAN MARTIN'; la referencia es la clave, con o sin estación emparejada
        capa = _coleccion(_punto("TOCACHE", -76.51, -8.18, pp=8, umbral=5, departamento="SAN MARTIN"))
        propia = EstacionRef("4720TOC0", "TOCACHE", "M", "AUTOMATICA", "San Martín", -8.18, -76.51)
        alertas = []
        for estaciones, cod in (([], None), ([propia], "4720TOC0")):
            conn, _ = self.correr(capa=capa, estaciones=estaciones)
            [[fila]] = conn.subidas()
            self.assertEqual(fila[2], cod)
            [[alerta]] = conn.params(tarea.SQL_ALERTA_LLUVIA)
            alertas.append(alerta)
        self.assertEqual(alertas[0], alertas[1])
        self.assertEqual(alertas[0][:2], ("TOCACHE@-8.18000,-76.51000", "San Martín"))

    def test_sql_fija_tipo_y_nivel(self):
        self.assertIn("'lluvia'", tarea.SQL_ALERTA_LLUVIA)
        self.assertIn("'aviso'", tarea.SQL_ALERTA_LLUVIA)
        self.assertEqual(tarea.SQL_ALERTA_LLUVIA.count("%s"), 9)
        self.assertEqual(tarea.SQL_BORRAR_ALERTAS_LLUVIA, "delete from alerta where tipo = 'lluvia'")
        self.assertIn("'public.alerta_lluvia_referencia_key'", tarea.SQL_HAY_ALERTA_LLUVIA)
        # _Conexion.vigentes_en_bd no ejecuta el SELECT: imita este texto (filtro de vigencia y
        # orden de las columnas), así que se fija entero
        self.assertEqual(tarea.SQL_LLUVIA_VIGENTE,
                         "select clave, nombre, departamento, provincia, pp_1h, umbral_1h, umbral_6h, "
                         "medido_en, lon, lat, cod from lluvia_senamhi where medido_en >= %s order by clave")
        # lo mismo con la serie: _Cursor.fetchall imita su filtro
        self.assertEqual(tarea.SQL_SERIE_LLUVIA,
                         "select cod, medido_en, precip_mm from lectura_lluvia "
                         "where cod = any(%s) and medido_en > %s and precip_mm is not null")


# SAN JUAN DE LURIGANCHO y dos vecinas reales, con coordenadas redondeadas (a 9,9 y 11,4 km), y una
# estación a 40 km. Sus filas en la tabla estacion tienen códigos de prueba (LIMA0 a LIMA3): con ellas
# la tarea guarda y suma su serie.
_SJL = ("SAN JUAN DE LURIGANCHO", -76.99, -11.98)
_VECINAS_SJL = (("CARABAYLLO", -77.03, -11.90), ("CAMPO DE MARTE", -77.04, -12.07))
_LEJANA = ("HUAROCHIRI LEJANA", -76.62, -11.95)
_ESTACIONES_LIMA = [EstacionRef(f"LIMA{i}", nombre, "M", "AUTOMATICA", "Lima", lat, lon)
                    for i, (nombre, lon, lat) in enumerate((_SJL, *_VECINAS_SJL, _LEJANA))]


def _punto_lima(nombre, lon, lat, pp=0, pp_acum=0, umbral=1, hora="19:00:00"):
    return _punto(nombre, lon, lat, pp=pp, umbral=umbral, pp_acum=pp_acum, hora=hora, departamento="LIMA")


class TestLluviaDudosa(_BaseTarea):
    """Lecturas que el acumulado del día o sus vecinas desmienten: sin alerta, contadas y en los avisos."""

    def _clave(self, nombre, lon, lat):
        return f"{nombre}@{lat:.5f},{lon:.5f}"

    def _sjl_con_pico(self, vecinas, hora_sjl="19:00:00", **kwargs):
        """
        SAN JUAN DE LURIGANCHO con 90 mm guardados en su serie a las 17:00 (y en su acumulado del día):
        90 mm en 6 h, 30 veces su referencia de 3. vecinas: (nombre, lon, lat, hora, serie de la vecina).
        """
        hasta = LAS_19 if hora_sjl == "19:00:00" else LAS_18
        puntos = [_punto_lima(*_SJL, pp_acum=90.0, hora=hora_sjl)]
        serie = _serie("LIMA0", lambda k: 90.0 if k == 2 else 0.0, hasta)
        for nombre, lon, lat, hora, serie_vecina in vecinas:
            puntos.append(_punto_lima(nombre, lon, lat, hora=hora))
            serie += serie_vecina
        return self.correr(capa=_coleccion(*puntos), estaciones=_ESTACIONES_LIMA, serie=serie, **kwargs)

    def _seca(self, i, hasta=LAS_19, mm=0.0):
        """La vecina i de _ESTACIONES_LIMA con su serie completa hasta `hasta` (la de esa hora la pone la capa)."""
        nombre, lon, lat = (_SJL, *_VECINAS_SJL, _LEJANA)[i]
        hora = hasta.astimezone(HORA_PERU).strftime("%H:%M:%S")
        return nombre, lon, lat, hora, _serie(f"LIMA{i}", mm, hasta)

    def test_vecinas_secas_y_diez_veces_la_referencia(self):
        conn, resumen = self._sjl_con_pico([self._seca(1), self._seca(2)])
        self.assertEqual(conn.params(tarea.SQL_ALERTA_LLUVIA), [])
        self.assertEqual((resumen["evaluadas"], resumen["alertas"], resumen["dudosas"], resumen["con_6h"]),
                         (3, 0, 1, 3))
        self.assertEqual(resumen["avisos"], [
            f"lluvia dudosa, sin alerta: {self._clave(*_SJL)}: 90 mm en la ventana de 6 h, 30 veces su "
            "referencia (3 mm), y sus 2 vecinas a 25 km o menos midieron menos de 1 mm"])
        self.assertEqual(resumen["fallas"], [])
        # se borran igual las de lluvia (la dudosa no deja la de antes)
        self.assertEqual(conn.params(tarea.SQL_BORRAR_ALERTAS_LLUVIA), [None])

    def test_una_vecina_con_lluvia_la_sostiene(self):
        conn, resumen = self._sjl_con_pico([self._seca(1), self._seca(2, mm=0.25)])   # 1.25 mm en sus 6 h
        [alertas] = conn.params(tarea.SQL_ALERTA_LLUVIA)
        self.assertEqual([(a[0], a[3], a[5]) for a in alertas], [(self._clave(*_SJL), 90.0, 6)])
        self.assertEqual((resumen["alertas"], resumen["dudosas"], resumen["avisos"]), (1, 0, []))

    def test_en_la_de_6_horas_cuentan_las_vecinas_de_una_hora_antes_o_despues(self):
        # ella en las 18:00 y sus vecinas ya en las 19:00 (la capa se llena durante la hora): comparables
        conn, resumen = self._sjl_con_pico([self._seca(1), self._seca(2)], hora_sjl="18:00:00")
        self.assertEqual(conn.params(tarea.SQL_ALERTA_LLUVIA), [])
        self.assertEqual((resumen["alertas"], resumen["dudosas"]), (0, 1))
        self.assertIn("y sus 2 vecinas a 25 km o menos midieron menos de 1 mm", resumen["avisos"][0])
        # al revés (ella en las 19:00, sus vecinas todavía en las 18:00), igual
        _, resumen = self._sjl_con_pico([self._seca(1, LAS_18), self._seca(2, LAS_18)])
        self.assertEqual((resumen["alertas"], resumen["dudosas"]), (0, 1))

    def test_vecinas_de_dos_horas_de_diferencia_o_lejanas_no_cuentan(self):
        # sin vecinas comparables no hay con qué contrastar: la alerta se escribe
        conn, resumen = self._sjl_con_pico([self._seca(1, LAS_19 - timedelta(hours=2)), self._seca(3)])
        [alertas] = conn.params(tarea.SQL_ALERTA_LLUVIA)
        self.assertEqual([a[0] for a in alertas], [self._clave(*_SJL)])
        self.assertEqual(resumen["dudosas"], 0)

    def test_vecina_sin_su_suma_de_6_horas_no_cuenta(self):
        # las vecinas vinieron secas en la hora y en el día (0 mm), pero sin su serie de 6 h: su acumulado
        # del día no es lluvia de 6 h y no desmiente a nadie
        vecinas = [(*v, "19:00:00", []) for v in _VECINAS_SJL]
        conn, resumen = self._sjl_con_pico(vecinas)
        [alertas] = conn.params(tarea.SQL_ALERTA_LLUVIA)
        self.assertEqual([(a[0], a[5]) for a in alertas], [(self._clave(*_SJL), 6)])
        self.assertEqual((resumen["dudosas"], resumen["con_6h"]), (0, 1))

    def test_en_la_de_una_hora_solo_cuentan_las_vecinas_de_la_misma_hora(self):
        # 12 mm en la hora frente a 1: una vecina seca en la hora anterior no dice nada de esta hora
        capa = _coleccion(_punto_lima(*_SJL, pp=12, pp_acum=12), _punto_lima(*_VECINAS_SJL[0], hora="18:00:00"))
        conn, resumen = self.correr(capa=capa, estaciones=[])
        [alertas] = conn.params(tarea.SQL_ALERTA_LLUVIA)
        self.assertEqual([(a[0], a[5]) for a in alertas], [(self._clave(*_SJL), 1)])
        self.assertEqual(resumen["dudosas"], 0)
        capa = _coleccion(_punto_lima(*_SJL, pp=12, pp_acum=12), _punto_lima(*_VECINAS_SJL[0]))
        _, resumen = self.correr(capa=capa, estaciones=[])
        self.assertEqual((resumen["alertas"], resumen["dudosas"]), (0, 1))
        self.assertIn("12 mm en la ventana de 1 h, 12 veces su referencia (1 mm), y su vecina", resumen["avisos"][0])

    def _bambamarca(self, pp_acum, serie, pp=4.0, hora="19:00:00", fecha="22/09/2026", ahora=AHORA, vecina=None):
        """BAMBAMARCA M (cod 472680EE, referencia 5 y 15) con su serie y, si se pide, una vecina a 2 km."""
        puntos = [_punto("BAMBAMARCA M", -78.52346, -6.67981, pp=pp, umbral=5, pp_acum=pp_acum, hora=hora,
                         fecha=fecha)]
        estaciones = list(ESTACIONES_REALES)
        if vecina is not None:
            puntos.append(_punto("OTRA", -78.53, -6.66, pp=0, umbral=5, pp_acum=0, hora=hora, fecha=fecha))
            estaciones.append(EstacionRef("4726OTRA", "OTRA", "M", "AUTOMATICA", "Cajamarca", -6.66, -78.53))
            serie = list(serie) + vecina
        return self.correr(capa=_coleccion(*puntos), estaciones=estaciones, serie=serie, ahora=ahora)

    def _alerta(self, conn):
        [[fila]] = conn.params(tarea.SQL_ALERTA_LLUVIA)
        referencia, zona, detalle, valor, umbral, ventana, *_ = fila
        self.assertEqual(referencia, "BAMBAMARCA M@-6.67981,-78.52346")
        return detalle, valor, umbral, ventana

    def test_la_serie_no_puede_pasar_de_lo_del_dia(self):
        # 5 horas de 6 mm y las 4 de la capa: 34 mm en 6 h frente a 15 (2 veces: las vecinas no lo
        # discutirían). Pero SENAMHI acumula 10 mm en todo el día: la serie guardada no es creíble
        conn, resumen = self._bambamarca(10.0, _serie("472680EE", 6.0, LAS_19))
        self.assertEqual(conn.params(tarea.SQL_ALERTA_LLUVIA), [])
        self.assertEqual((resumen["alertas"], resumen["dudosas"]), (0, 1))
        self.assertEqual(resumen["avisos"], ["lluvia dudosa, sin alerta: BAMBAMARCA M@-6.67981,-78.52346: sus "
                                             "lecturas de las 14:00 a las 19:00 suman 34 mm, pero la capa acumula "
                                             "10 mm en todo el día"])
        # la serie se pide una vez para la capa y otra para la BD, desde las 6 h antes de la lectura
        self.assertEqual(conn.params(tarea.SQL_SERIE_LLUVIA), [(["472680EE"], LAS_19 - timedelta(hours=6))] * 2)
        # con lo del día que la abarca (y 1 mm de tolerancia) la alerta sale: 34 mm en 6 h
        for pp_acum in (40.0, 33.0):
            conn, resumen = self._bambamarca(pp_acum, _serie("472680EE", 6.0, LAS_19))
            self.assertEqual(self._alerta(conn)[1:], (34.0, 15.0, 6), pp_acum)
            self.assertEqual(resumen["dudosas"], 0)
        _, resumen = self._bambamarca(32.9, _serie("472680EE", 6.0, LAS_19))
        self.assertEqual(resumen["dudosas"], 1)

    def test_lo_del_dia_mayor_que_la_serie_no_es_alerta_ni_dudosa(self):
        # al revés no se discute: con 150 mm en el día y 4 en sus 6 h no hay alerta (sale de la serie)
        conn, resumen = self._bambamarca(150.0, _serie("472680EE", 0.0, LAS_19))
        self.assertEqual(conn.params(tarea.SQL_ALERTA_LLUVIA), [])
        self.assertEqual((resumen["alertas"], resumen["dudosas"], resumen["avisos"]), (0, 0, []))

    def test_de_madrugada_solo_cuentan_las_horas_del_dia(self):
        # 23-09 a las 03:00 de Lima: 6 horas de 3 mm (desde las 22:00 del 22) = 18 mm frente a 15; del
        # día son las de las 00:00 a las 03:00 (12 mm), las que SENAMHI acumula desde la medianoche
        tres = datetime(2026, 9, 23, 3, tzinfo=HORA_PERU)
        ahora = tres + timedelta(minutes=40)
        serie = _serie("472680EE", 3.0, tres)
        conn, resumen = self._bambamarca(12.0, serie, pp=3.0, hora="03:00:00", fecha="23/09/2026", ahora=ahora)
        detalle, valor, umbral, ventana = self._alerta(conn)
        self.assertEqual((valor, umbral, ventana), (18.0, 15.0, 6))
        self.assertEqual(detalle, "En Bambamarca (provincia de P) llovió 18 mm en las 6 horas que terminaron a "
                                  "las 03:00. SENAMHI usa 15 mm en 6 horas como referencia para esta estación. Es "
                                  "lo que midió la estación, no un aviso oficial.")
        _, resumen = self._bambamarca(10.9, serie, pp=3.0, hora="03:00:00", fecha="23/09/2026", ahora=ahora)
        self.assertEqual(resumen["avisos"], ["lluvia dudosa, sin alerta: BAMBAMARCA M@-6.67981,-78.52346: sus "
                                             "lecturas de las 00:00 a las 03:00 suman 12 mm, pero la capa acumula "
                                             "10.9 mm en todo el día"])
        # a las 00:00 lo del día es solo la lectura de las 00:00
        cero = datetime(2026, 9, 23, 0, tzinfo=HORA_PERU)
        _, resumen = self._bambamarca(0.0, _serie("472680EE", 4.0, cero), pp=3.0, hora="00:00:00",
                                      fecha="23/09/2026", ahora=cero + timedelta(minutes=40))
        self.assertEqual(resumen["avisos"], ["lluvia dudosa, sin alerta: BAMBAMARCA M@-6.67981,-78.52346: su "
                                             "lectura de las 00:00 trae 3 mm, pero la capa acumula 0 mm en todo "
                                             "el día"])

    def test_pico_guardado_en_la_serie_no_se_confirma_solo(self):
        # la serie y la capa son el mismo dato: 160 mm en una hora de la serie (y en lo del día) con la
        # vecina seca en sus 6 h son dudosos aunque todo "cuadre" (las vecinas se miran igual)
        serie = _serie("472680EE", lambda k: 160.0 if k == 2 else 0.0, LAS_19)
        conn, resumen = self._bambamarca(160.0, serie, pp=0.0, vecina=_serie("4726OTRA", 0.0, LAS_19))
        self.assertEqual(conn.params(tarea.SQL_ALERTA_LLUVIA), [])
        self.assertEqual((resumen["alertas"], resumen["dudosas"]), (0, 1))
        self.assertIn("160 mm en la ventana de 6 h, 10.7 veces su referencia (15 mm), y su vecina", resumen["avisos"][0])


if __name__ == "__main__":
    unittest.main()
