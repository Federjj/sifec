"""
Tarea 'rios' (backend/ingesta/rios.py): avisos hidrológicos de SENAMHI con la API y la BD
simuladas. Sin red ni psycopg: solo librería estándar.

Usa las muestras reales de test_avisos_hidro.py (respuestas de la API del 18-12-2026: los 2 vigentes,
los historiales recortados de 2026 y 2025 y los detalles 67552 del Mashcón, 70615 de Enapu Perú,
70483 del Napo, 71148 de Requena y 71162 del Pachitea) y avisos armados aquí con la forma de la API
para los casos raros.
"""
import copy
import io
import json
import logging
import re
import sqlite3
import unittest
import urllib.error
from contextlib import contextmanager
from dataclasses import replace
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
from types import SimpleNamespace
from unittest import mock

from backend.connectors import _http
from backend.connectors import senamhi_avisos_hidro as sh
from backend.connectors import senamhi_hidrometria as red_hidro
from backend.connectors.senamhi import HORA_PERU
from backend.connectors.senamhi_avisos import ATRIBUCION
from backend.ingesta import rios as tarea
from backend.ingesta.guardar import SQL_LATIDO

MUESTRAS = Path(__file__).parent / "muestras"


def _cargar(nombre: str):
    return json.loads((MUESTRAS / nombre).read_bytes())


R_VIGENTES = _cargar("senamhi_api_hidro_vigentes_20261218.json")
R_2026 = _cargar("senamhi_api_hidro_historial_2026_20261218.json")
R_2025 = _cargar("senamhi_api_hidro_historial_2025_20261218.json")
D_MASHCON = _cargar("senamhi_api_hidro_detalle_67552_mashcon_20261218.json")
D_NAPO = _cargar("senamhi_api_hidro_detalle_70483_napo_20261218.json")
D_ENAPU = _cargar("senamhi_api_hidro_detalle_70615_enapu_20261218.json")
D_REQUENA = _cargar("senamhi_api_hidro_detalle_71148_requena_20261218.json")
D_PACHITEA = _cargar("senamhi_api_hidro_detalle_71162_pachitea_20261218.json")
NO_EXISTE = (MUESTRAS / "senamhi_api_hidro_detalle_404_20261218.json").read_bytes()
# Respaldo (21-12-2026 a las 14:02 de Lima): la capa de avisos vigentes del GeoServer (71176 de Puerto Inca, naranja,
# y 71148 de Requena, amarillo) y la de estaciones (para ver que la base de SENAMHI está al día).
CAPA_AVISOS = (MUESTRAS / "senamhi_geoserver_aviso_hidro_20261221.json").read_bytes()
CAPA_ESTACIONES = (MUESTRAS / "senamhi_geoserver_estaciones_20261221.json").read_bytes()
URL_RED = red_hidro.url_capa(red_hidro.CAPA_ESTACIONES)
# Sin otra indicación, el GeoServer tampoco responde (como cuando las dos fuentes caen).
CAIDAS = {sh.CAPA_URL: urllib.error.URLError(TimeoutError("timed out")),
          URL_RED: urllib.error.URLError(TimeoutError("timed out"))}
CAPAS = {sh.CAPA_URL: CAPA_AVISOS, URL_RED: CAPA_ESTACIONES}

AHORA = datetime(2026, 12, 18, 23, 30, tzinfo=timezone.utc)     # 18:30 del 18-12 en Lima
HOY = date(2026, 12, 18)
MASHCON, PACHITEA, REQUENA, NAPO, ENAPU = "220213", "231101", "250101", "240111", "47252718"
FILAS_MUESTRA = 239            # 226 de 2026, 11 de 2025 que terminaron desde el 18-12-2025 y 2 vigentes
RELLENO = tarea.MIN_FILAS + 10
TITULO_SITUACION = "SITUACIÓN ACTUAL DEL NIVEL DEL RÍO AMAZONAS - ESTACIÓN ENAPU PERÚ"
NOMBRE_NIVEL = {0: "Sin nivel", 2: "Moderada", 3: "Fuerte", 4: "Extrema"}
# Lecturas de la BD antes de bajar nada (_previos)
PREVIAS = [tarea.SQL_HAY_TABLA, tarea.SQL_VIGILADAS, tarea.SQL_CON_DETALLE, tarea.SQL_HAY_CAUCES, tarea.SQL_CAUCES]


def _bytes(respuesta) -> bytes:
    return json.dumps(respuesta, ensure_ascii=False).encode("utf-8")


def _respuesta(data) -> bytes:
    """Una respuesta de la API con este data (el resto del sobre, como el de la muestra)."""
    return _bytes({**R_VIGENTES, "data": data})


def _url(ca, ce):
    return sh.DETALLE_URL.format(ca=ca, ce=ce)


def _lista_urls(anio=2026):
    return [sh.VIGENTES_URL, sh.HISTORIAL_URL.format(anio=anio), sh.HISTORIAL_URL.format(anio=anio - 1)]


def _item(ca, ce=MASHCON, numero=None, status="Finalizado", ini="17/12/2026 06:00", fin="18/12/2026 16:00", nivel=2,
          titulo="INCREMENTO DEL CAUDAL DEL RÍO MASHCÓN - ESTACIÓN MASHCÓN"):
    """Un aviso con la forma de los de la API (los de la lista de vigentes llevan status 'Vigente')."""
    return {"id": ca, "number": numero or ca, "title": titulo, "status": status,
            "startDate": f"{ini} horas", "endDate": f"{fin} horas", "stationCode": ce, "stationName": "MASHCÓN",
            "level": {"code": nivel, "name": NOMBRE_NIVEL.get(nivel, "?"), "colorBackground": "#ffff00",
                      "colorText": "#000000"},
            "emissionDate": f"{ini} horas", "term": "Muy corto plazo", "waterBody": "MASHCÓN", "department": "CAJAMARCA",
            "zoneCode": "03", "zoneName": "DIRECCION ZONAL 3", "latitude": None, "longitude": None}


def _vigente(ca, **kw):
    return _item(ca, status="Vigente", **kw)


def _web(vigentes=(), actual=(), anterior=(), ahora=AHORA, relleno=RELLENO) -> dict:
    """
    {url: respuesta} de la lista: los vigentes y el historial de este año y del anterior (años de Lima de
    `ahora`), más `relleno` avisos finalizados hace 30 días (los justos para pasar MIN_FILAS): el primero es
    del Mashcón (que tiene avisos todos los años), los demás de otra estación.
    """
    hoy = ahora.astimezone(HORA_PERU).date()
    dia = hoy - timedelta(days=30)
    viejos = [_item(900000 + i, ce=MASHCON if i == 0 else "999999", ini=f"{dia:%d/%m/%Y} 06:00",
                    fin=f"{dia:%d/%m/%Y} 18:00") for i in range(relleno)]
    historial = {hoy.year: list(actual), hoy.year - 1: list(anterior)}
    historial[dia.year] += viejos
    return {sh.VIGENTES_URL: _respuesta(list(vigentes)),
            **{sh.HISTORIAL_URL.format(anio=a): _respuesta(x) for a, x in historial.items()}}


def _web_muestra(**kw) -> dict:
    return _web(R_VIGENTES["data"], R_2026["data"], R_2025["data"], **kw)


DETALLES_MUESTRA = {_url(71162, PACHITEA): _bytes(D_PACHITEA), _url(71148, REQUENA): _bytes(D_REQUENA)}
FIN_19 = "sábado, 19 de diciembre de 2026 a las 16:00 horas"     # el fin de un detalle que termina el 19-12 a las 16:00


def _detalle(ca, numero=None, nivel=4, fin="viernes, 18 de diciembre de 2026 a las 16:00 horas", base=D_MASHCON,
             **cambios) -> bytes:
    """
    Un detalle real (por defecto el del aviso 1169 del Mashcón: rojo, 30.17 m3/s, umbral 18, leyenda de
    desborde, ascending true) como si fuera del aviso `ca` y terminara a la hora `fin` (la que da _item por
    defecto). cambios: campos de hydrologicalWarning (None: se quita).
    """
    d = copy.deepcopy(base)
    w = d["data"]["hydrologicalWarning"]
    w.update(id=ca, number=numero or ca, numberTitle=f"Aviso N° {numero or ca}", endDate=fin,
             level={**w["level"], "code": nivel, "name": NOMBRE_NIVEL[nivel]})
    for k, v in cambios.items():
        if v is None:
            w.pop(k, None)
        else:
            w[k] = v
    return _bytes(d)


class _Web:
    """
    La API de SENAMHI simulada: {url: bytes o excepción}; anota los pedidos en orden. reloj: el de la tarea
    (time.monotonic de rios), que cada pedido adelanta `segundos` (SENAMHI lento).
    """

    def __init__(self, paginas, segundos=0):
        self.paginas, self.pedidos, self.segundos, self.reloj = {**CAIDAS, **paginas}, [], segundos, 0.0

    def get_bytes(self, url, max_bytes=None):
        self.pedidos.append(url)
        self.reloj += self.segundos
        r = self.paginas[url]
        if isinstance(r, Exception):
            raise r
        return r


class _Cursor:
    def __init__(self, conn):
        self.conn, self.ultima, self.params, self.rowcount = conn, None, None, -1

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False

    def _trigger(self, a):
        """El trigger aviso_hidrologico_sentido: el sentido sale del título y de la leyenda guardada."""
        if a.get("titulo") is not None:
            a["sentido"] = sh.sentido_del_aviso(a["titulo"], a.get("significado_rojo"))

    def execute(self, sql, params=None):
        c = self.conn
        c.registro.append((sql, params))
        self.ultima, self.params = sql, params
        if sql == tarea.SQL_NO_VIGENTES:
            for ca, a in c.avisos.items():
                if a["vigente"] and ca not in params[0]:
                    a["vigente"] = False
        elif sql == tarea.SQL_PURGA:
            viejos = [ca for ca, a in c.avisos.items() if a["fin_dia"] < params[0]]
            for ca in viejos:
                del c.avisos[ca]
            self.rowcount = len(viejos)
        elif sql == tarea.SQL_BORRAR_ALERTAS:
            c.alertas.clear()
        elif sql == tarea.SQL_BORRAR_ALERTAS_DE:
            c.alertas = [a for a in c.alertas if a["referencia"] not in params[0]]

    def executemany(self, sql, filas):
        filas = list(filas)
        self.conn.registro.append((sql, filas))
        if sql == tarea.SQL_AVISO:          # upsert: solo las columnas de la lista; nivel = coalesce(nuevo, viejo);
            for p in filas:                 # un sentido 'indeterminado' no pisa el que fijó el detalle
                a = self.conn.avisos.setdefault(p["ca"], {"inicio": None, "nivel": None})
                a.update({k: v for k, v in p.items() if not (k == "nivel" and v is None)
                          and not (k == "sentido" and v == "indeterminado" and a.get("sentido"))})
                self._trigger(a)
        elif sql == tarea.SQL_DETALLE:      # nivel = coalesce(el de la lista, el del detalle); sentido = coalesce(nuevo, viejo)
            for p in filas:
                a = self.conn.avisos[p["ca"]]
                nivel = a["nivel"] if a.get("nivel") is not None else p["nivel"]
                sentido = p["sentido"] if p["sentido"] is not None else a.get("sentido")
                a.update(p)
                a["nivel"], a["sentido"] = nivel, sentido
                self._trigger(a)
        elif sql in (tarea.SQL_ALERTA_HIDRO, tarea.SQL_ALERTA_HIDRO_SIN_CAUCES):
            self.conn.alertas += filas
        elif sql == tarea.SQL_AVISO_CAPA:   # el respaldo (ver el SQL; test_sql_del_respaldo_en_sqlite lo corre)
            ahora = self.conn.ahora
            for p in filas:
                a = self.conn.avisos.get(p["ca"])
                if a is None:
                    a = self.conn.avisos[p["ca"]] = {**p, "fin": None, "emision": None}
                else:
                    sigue = a.get("fin") is not None and a["fin"] > ahora
                    if not (sigue and a.get("nivel") == p["nivel"]):
                        a["emision"] = None
                    if not sigue:
                        a.update(fin=None, duracion_h=None, fin_dia=max(a["fin_dia"], p["fin_dia"]))
                    a.update(nivel=p["nivel"], vigente=True, inicio=a.get("inicio") or p["inicio"],
                             significado_rojo=a.get("significado_rojo") or p["significado_rojo"])
                self._trigger(a)

    def fetchone(self):
        if self.ultima == tarea.SQL_HAY_CAUCES:
            return (self.conn.hay_cauces,)
        if self.ultima == tarea.SQL_HAY_RED:
            return (self.conn.red is not None,)
        assert self.ultima == tarea.SQL_HAY_TABLA, self.ultima
        return (self.conn.migrada,)

    def fetchall(self):
        c = self.conn
        if self.ultima == tarea.SQL_VIGILADAS:
            return [(ce,) for ce in c.vigiladas]
        if self.ultima == tarea.SQL_CAUCES:
            return [(ce,) for ce in c.cauces]
        if self.ultima == tarea.SQL_EN_CURSO:
            return [(ca, a.get("nivel"), a.get("sentido"), a.get("fin"), a.get("valor"), a.get("unidad"),
                     a.get("umbral_rojo"), a.get("areas"), a.get("significado_rojo"))
                    for ca, a in c.avisos.items() if ca in self.params[0]]
        if self.ultima == tarea.SQL_DEPTO_ESTACION:
            return [(cod, d) for cod, d in c.estaciones.items() if cod in self.params[0]]
        if self.ultima == tarea.SQL_DEPTO_CAUCE:
            return [(cod, d) for cod, d in c.cauces_depto.items() if cod in self.params[0]]
        if self.ultima == tarea.SQL_RED:
            return [(cod, *datos) for cod, datos in c.red.items()]
        if self.ultima == tarea.SQL_CON_DETALLE:
            return [(ca, a["fin"].astimezone(HORA_PERU).date() if a.get("fin") else None, a.get("nivel"), a.get("sentido"))
                    for ca, a in c.avisos.items() if a.get("inicio") is not None and a.get("emision") is not None]
        assert self.ultima == tarea.SQL_SIGUEN, self.ultima   # con now() = la hora de la corrida
        return sorted(((ca, a["numero"], a["fin"]) for ca, a in c.avisos.items()
                       if a["vigente"] and a.get("fin") is not None and a["fin"] > c.ahora and ca not in self.params[0]),
                      key=lambda x: (x[2], x[0]))


class _Conexion:
    """
    Anota cada sentencia y lleva aviso_hidrologico en memoria ({ca: columnas}, con el sentido que fija
    el trigger) y las alertas 'aviso_hidro' (los parámetros de SQL_ALERTA_HIDRO). vigiladas: las
    estaciones de rio_vigilado. migrada: si están las tablas. cauces: las estaciones SENAMHI de
    rio_cauce (armadas con los códigos de la web vieja); hay_cauces: si está esa tabla. estaciones:
    {código: departamento} de la tabla estacion; cauces_depto: {código: rio_cauce.departamento}.
    """

    def __init__(self, vigiladas=(MASHCON,), avisos=None, migrada=True, cauces=(), hay_cauces=True, estaciones=None,
                 cauces_depto=None, alertas=(), red=None):
        self.vigiladas, self.migrada, self.red, self.ahora = list(vigiladas), migrada, red, None   # red: hidro_senamhi_estacion
        self.cauces, self.hay_cauces = list(cauces), hay_cauces
        self.avisos = {ca: dict(a) for ca, a in (avisos or {}).items()}
        self.estaciones, self.cauces_depto = dict(estaciones or {}), dict(cauces_depto or {})
        self.alertas = list(alertas)
        self.registro = []

    def cursor(self):
        return _Cursor(self)

    def params(self, sql):
        return [p for s, p in self.registro if s == sql]

    def sentencias(self):
        return [s for s, _ in self.registro]


class _ConTarea(unittest.TestCase):
    """La tarea con la API y la BD simuladas (sin pruebas propias: las usan TestTarea y TestRespaldo)."""

    def setUp(self):
        logging.disable(logging.ERROR)   # la tarea avisa de las fallas simuladas
        self.addCleanup(logging.disable, logging.NOTSET)

    def correr(self, conn=None, web=None, detalles=None, ahora=AHORA, segundos=0):
        conn = conn or _Conexion()
        conn.registro.clear()                    # una segunda corrida sobre la misma BD
        conn.ahora = ahora
        paginas = {**(_web_muestra(ahora=ahora) if web is None else web), **(detalles or {})}
        self.web = _Web(paginas, segundos)
        self.pausas = 0

        @contextmanager
        def falso_conectar():
            yield conn

        def falsa_pausa():
            self.pausas += 1

        self.excepcion = None
        with mock.patch.object(tarea, "conectar", falso_conectar), \
             mock.patch.object(tarea, "time", SimpleNamespace(monotonic=lambda: self.web.reloj)), \
             mock.patch.object(sh, "pausa", falsa_pausa), \
             mock.patch.object(_http, "get_bytes", self.web.get_bytes), \
             mock.patch.object(_http.time, "sleep", lambda s: None):
            try:
                devuelto = tarea.actualizar(ahora)
            except Exception as e:
                self.excepcion, devuelto = e, None
        [(servicio, datos)] = conn.params(SQL_LATIDO)   # el latido se escribe siempre
        self.assertEqual(servicio, "rios")
        resumen = json.loads(datos)
        if devuelto is not None:
            self.assertEqual(resumen, devuelto)
        return conn, resumen


class TestTarea(_ConTarea):
    def test_corrida_con_la_muestra(self):
        conn, resumen = self.correr(detalles=DETALLES_MUESTRA)
        self.assertIsNone(self.excepcion)
        # ningún aviso del Mashcón está vigente; se piden los vigentes y el historial de 2026 y 2025, y el
        # detalle de los 2 vigentes del país (el más nuevo primero), en serie y con pausa
        self.assertEqual(self.web.pedidos, _lista_urls() + [_url(71162, PACHITEA), _url(71148, REQUENA)])
        self.assertEqual(self.pausas, 4)
        s = conn.sentencias()
        self.assertEqual(s[:len(PREVIAS)], PREVIAS)
        self.assertEqual(s[len(PREVIAS):], [tarea.SQL_CANDADO, tarea.SQL_AVISO, tarea.SQL_NO_VIGENTES, tarea.SQL_DETALLE,
                                            tarea.SQL_EN_CURSO, tarea.SQL_BORRAR_ALERTAS, tarea.SQL_ALERTA_HIDRO,
                                            tarea.SQL_PURGA, SQL_LATIDO])   # el candado primero
        [filas] = conn.params(tarea.SQL_AVISO)
        self.assertEqual(len(filas), FILAS_MUESTRA + RELLENO)        # upsert de todas las filas
        f = next(p for p in filas if p["ca"] == 67739)
        self.assertEqual(f, {"ca": 67739, "ce": MASHCON, "numero": 1233,
                             "titulo": "INCREMENTO DEL CAUDAL DEL RÍO MASHCÓN - ESTACIÓN MASHCÓN", "nivel": 2,
                             "sentido": "crecida", "inicio_dia": date(2026, 3, 17), "fin_dia": date(2026, 3, 18),
                             "duracion_h": 24, "vigente": False,
                             "url": "https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/avisos-hidrologicos/"
                                    "67739?stationCode=220213"})
        # "SITUACIÓN ACTUAL ..." entra como indeterminado (el 1169 del Mashcón ya terminó: no se lee su detalle)
        self.assertEqual(next(p for p in filas if p["ca"] == 67552)["sentido"], "indeterminado")
        [(vigentes,)] = conn.params(tarea.SQL_NO_VIGENTES)
        self.assertEqual(sorted(vigentes), [71148, 71162])
        [ds] = conn.params(tarea.SQL_DETALLE)
        d = ds[0]
        self.assertEqual(set(d), {"ca", "nivel", "sentido", "emision", "inicio", "fin", "valor", "unidad",
                                  "umbral_rojo", "areas", "significado_rojo"})    # solo columnas
        self.assertEqual((d["ca"], d["valor"], d["unidad"], d["umbral_rojo"], d["nivel"], d["sentido"]),
                         (71162, 7.44, "m", 9.6, 2, "crecida"))
        self.assertEqual((d["inicio"].isoformat(), d["fin"].isoformat(), d["emision"].isoformat()),
                         ("2026-12-18T06:00:00-05:00", "2026-12-19T14:00:00-05:00", "2026-12-18T07:58:00-05:00"))
        self.assertTrue(d["areas"].startswith("Las potenciales áreas de afectación serían los centros poblados de "
                                              "PUERTO INCA"))
        self.assertTrue(d["significado_rojo"].startswith("Probable desborde del río"))
        self.assertEqual(conn.params(tarea.SQL_PURGA), [(HOY - timedelta(days=400),)])
        self.assertEqual(resumen, {
            "via": "api", "filas": FILAS_MUESTRA + RELLENO, "vigentes": 2,
            "vigilados": [{"ce": MASHCON, "numero": 1844, "nivel": 2, "vigente": False, "fin_dia": "2026-12-07"}],
            "detalles": [71162, 71148], "indeterminados": [], "purgados": 0, "alertas": 2, "fallas": [], "avisos": [],
            "atribucion": ATRIBUCION,
        })
        # la corrida siguiente no vuelve a pedir ningún detalle ni pisa lo guardado
        _, resumen = self.correr(conn)
        self.assertEqual(self.web.pedidos, _lista_urls())
        self.assertEqual((resumen["detalles"], resumen["indeterminados"]), ([], []))
        self.assertEqual(conn.avisos[71162]["valor"], 7.44)

    def test_detalle_de_un_vigilado_vigente(self):
        # Requena es vigilada: su aviso vigente se pide primero, antes que el más nuevo del resto del país
        conn = _Conexion(vigiladas=[MASHCON, REQUENA])
        conn, resumen = self.correr(conn, detalles=DETALLES_MUESTRA)
        self.assertIsNone(self.excepcion)
        self.assertEqual(self.web.pedidos[3:], [_url(71148, REQUENA), _url(71162, PACHITEA)])
        self.assertEqual(self.pausas, 4)         # en serie y con pausa
        [ds] = conn.params(tarea.SQL_DETALLE)
        d = next(x for x in ds if x["ca"] == 71148)
        self.assertEqual((d["valor"], d["unidad"], d["umbral_rojo"]), (128.16, "m.s.n.m", 129.22))
        self.assertEqual(d["fin"].isoformat(), "2026-12-20T17:00:00-05:00")
        self.assertEqual((d["nivel"], d["sentido"]), (2, "crecida"))
        self.assertTrue(d["significado_rojo"].startswith("Previsión de desborde del río"))
        self.assertNotIn("numero", d)            # no es una columna
        self.assertEqual(resumen["detalles"][0], 71148)
        self.assertEqual(resumen["vigilados"], [
            {"ce": MASHCON, "numero": 1844, "nivel": 2, "vigente": False, "fin_dia": "2026-12-07"},
            {"ce": REQUENA, "numero": 1924, "nivel": 2, "vigente": True, "fin_dia": "2026-12-20"},
        ])
        # la siguiente corrida ya no lo pide
        _, resumen = self.correr(conn)
        self.assertEqual(self.web.pedidos, _lista_urls())
        self.assertEqual(resumen["detalles"], [])
        self.assertEqual(conn.avisos[71148]["valor"], 128.16)   # el upsert de la lista no pisa el detalle

    def test_todos_los_vigentes_vigilados_primero_y_como_maximo_10(self):
        vigentes = [_vigente(1000 + i, ini=f"{1 + i:02d}/12/2026 06:00") for i in range(13)]
        # 3000 (Napo, no vigilado) es el más nuevo de todos, pero va después de los vigilados
        vigentes.append(_vigente(3000, ce=NAPO, ini="18/12/2026 06:00"))
        historial = [_item(2000, ini="01/08/2026 06:00", fin="02/08/2026 06:00")]
        ya = {1012: {"vigente": True, "inicio": datetime(2026, 12, 13, 11, tzinfo=timezone.utc),
                     "emision": datetime(2026, 12, 13, 12, tzinfo=timezone.utc),
                     "fin_dia": date(2026, 12, 18)}}   # ya tiene detalle
        conn = _Conexion(avisos=ya)
        detalles = {_url(1000 + i, MASHCON): _detalle(1000 + i) for i in range(13)}
        conn, resumen = self.correr(conn, web=_web(vigentes, historial), detalles=detalles)
        self.assertIsNone(self.excepcion)
        # los vigilados más nuevos primero; el 1012 ya tenía detalle; 1001, 1000 y 3000 quedan para la próxima
        pedidos = list(range(1011, 1001, -1))
        self.assertEqual(self.web.pedidos, _lista_urls() + [_url(ca, MASHCON) for ca in pedidos])
        self.assertEqual(self.pausas, 2 + 10)
        self.assertEqual(resumen["detalles"], pedidos)
        self.assertEqual([d["ca"] for d in conn.params(tarea.SQL_DETALLE)[0]], pedidos)
        self.assertEqual(resumen["avisos"], ["3 avisos vigentes sin detalle quedan para la próxima corrida "
                                             "(máximo 10 por corrida)"])
        self.assertEqual(resumen["fallas"], [])
        self.assertEqual(resumen["indeterminados"], [])   # todos son "INCREMENTO ...": el título ya dice crecida
        self.assertEqual(len(resumen["vigilados"]), 13)    # los 13 vigentes (el último ya es uno de ellos)
        # sin estaciones vigiladas mandan solo las fechas: 3000 es el primero
        self.correr(_Conexion(vigiladas=[]), web=_web(vigentes, historial),
                    detalles={**detalles, _url(3000, NAPO): _detalle(3000)})
        self.assertEqual(self.web.pedidos[3], _url(3000, NAPO))

    def _enapu(self, nivel=3):
        """
        El aviso 1649 de Enapu Perú ("SITUACIÓN ACTUAL ..."), vigente el 19-10-2026, y esa hora. La API
        publica la estación como '47252718' (ENAPU); la BD la guarda como '240102', el código de la web vieja.
        nivel: el de la lista (el aviso real es naranja).
        """
        fila = _vigente(70615, ce=ENAPU, numero=1649, ini="13/10/2026 06:00", fin="20/10/2026 12:00", nivel=nivel,
                        titulo=TITULO_SITUACION)
        ahora = datetime(2026, 10, 19, 23, 0, tzinfo=timezone.utc)
        return _web([fila], ahora=ahora), ahora

    def test_situacion_actual_toma_el_sentido_de_la_leyenda(self):
        # la fila dice "SITUACIÓN ACTUAL DEL NIVEL ..." (indeterminado); el detalle real de Enapu Perú
        # (aviso 1649) tiene la leyenda de vaciante: queda 'descenso' y no enciende ningún río
        web, ahora = self._enapu()
        conn, resumen = self.correr(web=web, detalles={_url(70615, ENAPU): _bytes(D_ENAPU)}, ahora=ahora)
        self.assertIsNone(self.excepcion)
        self.assertEqual(self.web.pedidos, _lista_urls() + [_url(70615, ENAPU)])   # el detalle, con el código de la API
        [filas] = conn.params(tarea.SQL_AVISO)
        f = next(p for p in filas if p["ca"] == 70615)
        self.assertEqual((f["sentido"], f["ce"]), ("indeterminado", "240102"))
        self.assertTrue(f["url"].endswith("/avisos-hidrologicos/70615?stationCode=47252718"))
        [[d]] = conn.params(tarea.SQL_DETALLE)
        self.assertEqual((d["ca"], d["sentido"], d["valor"], d["unidad"], d["umbral_rojo"]),
                         (70615, "descenso", 108.66, "m.s.n.m", 107.96))
        self.assertIn("encallamiento", d["significado_rojo"])
        a = conn.avisos[70615]
        self.assertEqual((a["sentido"], a["nivel"], a["vigente"]), ("descenso", 3, True))
        self.assertEqual((resumen["detalles"], resumen["indeterminados"], resumen["avisos"], resumen["fallas"]),
                         ([70615], [], [], []))
        # la lista de la hora siguiente (mismo título) no devuelve el sentido a 'indeterminado'
        self.correr(conn, web=web, ahora=ahora + timedelta(hours=1))
        self.assertEqual(self.web.pedidos, _lista_urls())
        self.assertEqual(conn.avisos[70615]["sentido"], "descenso")

    def test_sin_detalle_o_sin_leyenda_clara_queda_indeterminado(self):
        web, ahora = self._enapu()
        # sin tiempo para el detalle: el latido lo cuenta como indeterminado y su alerta es 'aviso' (no indica si es
        # crecida o descenso, pero no se calla)
        with mock.patch.object(tarea, "PLAZO_S", -1):
            conn, resumen = self.correr(web=web, ahora=ahora)
        self.assertEqual(resumen["indeterminados"], [70615])
        self.assertEqual(conn.avisos[70615]["sentido"], "indeterminado")
        [a] = conn.alertas
        self.assertEqual((a["referencia"], a["nivel"], a["zona"], a["valor"], a["hasta"]),
                         ("SENAMHI hidro N.º 1649", "aviso", "Cajamarca", None, datetime(2026, 10, 20, 12, tzinfo=HORA_PERU)))
        self.assertEqual(a["detalle"], "SENAMHI emitió un aviso hidrológico naranja para el río Mashcón (estación "
                                       "Mashcón); no indica si es crecida o descenso.")
        self.assertEqual(resumen["alertas"], 1)
        # el amarillo, igual: su fila 'aviso' con su color (antes no tenía fila)
        amarillo, _ = self._enapu(nivel=2)
        with mock.patch.object(tarea, "PLAZO_S", -1):
            conn, resumen = self.correr(web=amarillo, ahora=ahora)
        self.assertEqual(resumen["indeterminados"], [70615])
        self.assertEqual([(a["referencia"], a["nivel"], a["detalle"]) for a in conn.alertas],
                         [("SENAMHI hidro N.º 1649", "aviso", "SENAMHI emitió un aviso hidrológico amarillo para el río "
                                                              "Mashcón (estación Mashcón); no indica si es crecida o "
                                                              "descenso.")])
        # con detalle pero una leyenda que no habla ni de desborde ni de descenso: igual, y se anota con la
        # tendencia que marca SENAMHI (que la BD no usa para decidir)
        neutra = copy.deepcopy(D_ENAPU)
        for ley in neutra["data"]["legends"]:
            ley["danger"] = ley["danger"].replace("mayor descenso en el", "cambio en el").replace("encallamiento", "x")
        conn, resumen = self.correr(web=web, detalles={_url(70615, ENAPU): _bytes(neutra)}, ahora=ahora)
        self.assertEqual(resumen["detalles"], [70615])
        self.assertEqual(resumen["indeterminados"], [70615])
        self.assertEqual(resumen["avisos"], ["detalle 70615 (aviso 1649): la leyenda no dice si es crecida o vaciante; "
                                             "queda indeterminado (cuenta como aviso); SENAMHI marca tendencia "
                                             "de descenso"])
        [[d]] = conn.params(tarea.SQL_DETALLE)
        self.assertIsNone(d["sentido"])                     # coalesce(null, sentido): no se toca
        self.assertEqual(conn.avisos[70615]["sentido"], "indeterminado")
        self.assertEqual(conn.avisos[70615]["valor"], 108.66)   # el resto del detalle sí se guarda
        self.assertEqual([(a["referencia"], a["nivel"], a["valor"]) for a in conn.alertas],
                         [("SENAMHI hidro N.º 1649", "aviso", 108.66)])
        # sin tendencia tampoco
        del neutra["data"]["hydrologicalWarning"]["ascending"], neutra["data"]["hydrologicalWarning"]["ascendingName"]
        _, resumen = self.correr(web=web, detalles={_url(70615, ENAPU): _bytes(neutra)}, ahora=ahora)
        self.assertEqual(resumen["avisos"], ["detalle 70615 (aviso 1649): la leyenda no dice si es crecida o vaciante; "
                                             "queda indeterminado (cuenta como aviso)"])

    def test_titulo_explicito_manda_sobre_la_leyenda(self):
        # "INCREMENTO ..." con el detalle del Napo (leyenda de vaciante y ascending false): se deja crecida y se anota
        conn, resumen = self.correr(web=_web([_vigente(7000)]),
                                    detalles={_url(7000, MASHCON): _detalle(7000, base=D_NAPO, nivel=2)})
        self.assertEqual(conn.avisos[7000]["sentido"], "crecida")
        self.assertEqual(resumen["avisos"], ["detalle 7000 (aviso 7000): el título dice crecida y la leyenda del detalle "
                                             "(y la tendencia que marca SENAMHI), descenso; se deja crecida"])
        self.assertEqual(resumen["indeterminados"], [])

    def test_tendencia_que_contradice_se_anota(self):
        # la BD decide por título y leyenda (trigger aviso_hidrologico_sentido): la tendencia solo se anota
        situacion = _vigente(7000, titulo="SITUACIÓN ACTUAL DEL CAUDAL DEL RÍO MASHCÓN - ESTACIÓN MASHCÓN")
        conn, resumen = self.correr(web=_web([situacion]),
                                    detalles={_url(7000, MASHCON): _detalle(7000, ascending=False, ascendingName=None)})
        self.assertEqual(conn.avisos[7000]["sentido"], "crecida")          # por la leyenda de desborde
        self.assertEqual(resumen["avisos"], ["detalle 7000 (aviso 7000): SENAMHI marca tendencia de descenso pero la "
                                             "leyenda dice crecida; se deja crecida"])
        conn, resumen = self.correr(web=_web([_vigente(7000)]),
                                    detalles={_url(7000, MASHCON): _detalle(7000, ascending=False, ascendingName=None)})
        self.assertEqual(resumen["avisos"], ["detalle 7000 (aviso 7000): SENAMHI marca tendencia de descenso pero el "
                                             "título dice crecida; se deja crecida"])
        self.assertEqual(resumen["fallas"], [])

    def test_vigente_false_para_los_demas(self):
        previos = {
            # vigente en la BD, ahora en el historial (Finalizado)
            5000: {"vigente": True, "inicio": None, "fin_dia": date(2026, 12, 18)},
            # vigente en la BD y ya no está en la lista
            4000: {"vigente": True, "inicio": None, "fin_dia": date(2025, 12, 1)},
            # terminó hace más de 400 días: se purga
            3000: {"vigente": False, "inicio": None, "fin_dia": date(2025, 11, 1)},
        }
        conn = _Conexion(avisos=previos)
        conn, resumen = self.correr(conn, web=_web([_vigente(6000)], [_item(5000)]),
                                    detalles={_url(6000, MASHCON): _detalle(6000)})
        self.assertIsNone(self.excepcion)
        self.assertEqual(conn.params(tarea.SQL_NO_VIGENTES), [([6000],)])
        self.assertFalse(conn.avisos[5000]["vigente"])
        self.assertFalse(conn.avisos[4000]["vigente"])
        self.assertTrue(conn.avisos[6000]["vigente"])
        self.assertNotIn(3000, conn.avisos)
        self.assertEqual(resumen["purgados"], 1)
        self.assertEqual(resumen["vigilados"], [{"ce": MASHCON, "numero": 6000, "nivel": 2, "vigente": True,
                                                 "fin_dia": "2026-12-18"}])

    def test_lista_rara_no_escribe(self):
        conn, resumen = self.correr(web=_web([_vigente(1)], relleno=tarea.MIN_FILAS - 10))
        self.assertIsInstance(self.excepcion, ValueError)
        self.assertEqual(conn.sentencias(), PREVIAS + [SQL_LATIDO])
        # ni siquiera pide el detalle del vigente; el respaldo (caído) sí se intenta
        self.assertEqual(self.web.pedidos, _lista_urls() + [sh.CAPA_URL] * sh.INTENTOS_CAPA)
        self.assertEqual(resumen["fallas"], ["lista_rara"])
        self.assertEqual(resumen["filas"], tarea.MIN_FILAS - 9)
        self.assertIn(f"la lista de 12 meses trae {tarea.MIN_FILAS - 9} avisos legibles", resumen["avisos"][0])
        # un historial vacío (status true, data []), como si la API filtrara o paginara: igual
        conn, resumen = self.correr(web=_web([_vigente(1)], relleno=0))
        self.assertEqual((resumen["fallas"], resumen["filas"]), (["lista_rara"], 1))
        self.assertNotIn(tarea.SQL_NO_VIGENTES, conn.sentencias())
        # avisos que ya no se entienden (SENAMHI renombró un campo): igual
        renombrados = [{("codigoEstacion" if k == "stationCode" else k): v for k, v in x.items()} for x in R_2026["data"]]
        conn, resumen = self.correr(web=_web([], renombrados, relleno=0))
        self.assertEqual((resumen["fallas"], resumen["filas"]), (["lista_rara"], 0))
        self.assertNotIn(tarea.SQL_AVISO, conn.sentencias())
        # los que terminaron hace más de 12 meses no cuentan
        viejos = [_item(800000 + i, ce="999999", ini="01/06/2025 06:00", fin="02/06/2025 06:00") for i in range(RELLENO)]
        _, resumen = self.correr(web=_web([], [], viejos, relleno=0))
        self.assertEqual((resumen["fallas"], resumen["filas"]), (["lista_rara"], 0))

    def test_lista_caida(self):
        web = _web_muestra()
        web[sh.VIGENTES_URL] = OSError("timed out")
        conn, resumen = self.correr(web=web)
        self.assertIsInstance(self.excepcion, OSError)        # se relanza la del pedido
        self.assertEqual(self.web.pedidos, [sh.VIGENTES_URL] * _http.INTENTOS + [sh.CAPA_URL] * sh.INTENTOS_CAPA)
        self.assertNotIn(tarea.SQL_CANDADO, conn.sentencias())
        self.assertEqual(resumen, {"via": None, "filas": None, "vigentes": None, "vigilados": [], "detalles": [],
                                   "indeterminados": [], "purgados": None, "alertas": None, "fallas": ["lista"],
                                   "avisos": ["lista: OSError: timed out",
                                              "respaldo: capa g_dbphisis:aviso_hidro_pub: URLError: <urlopen error "
                                              "timed out>"], "atribucion": ATRIBUCION})

    def test_respuesta_que_no_es_la_de_la_api(self):
        h2025, h2026 = sh.HISTORIAL_URL.format(anio=2025), sh.HISTORIAL_URL.format(anio=2026)
        casos = ((h2025, b'{"status":false,"message":"Error interno","data":null}', "status False a " + h2025 +
                  ": Error interno"),
                 (sh.VIGENTES_URL, b"<html>Redirigiendo a observatorio.senamhi.gob.pe</html>", "no es JSON"),
                 (h2026, b'{"status":true,"data":{"items":[]}}', "trae data de tipo dict"),
                 (h2026, urllib.error.HTTPError(h2026, 400, "Bad Request", {}, io.BytesIO(
                     '{"status":false,"message":"La solicitud tiene campos inválidos","data":null}'.encode())),
                  "HTTP 400 a " + h2026 + ": La solicitud tiene campos inválidos"))
        for url, cuerpo, mensaje in casos:
            web = _web_muestra()
            web[url] = cuerpo
            conn, resumen = self.correr(web=web)
            self.assertIsInstance(self.excepcion, ValueError)
            self.assertEqual(resumen["fallas"], ["lista"])
            self.assertIn(mensaje, resumen["avisos"][0])
            self.assertNotIn(tarea.SQL_CANDADO, conn.sentencias())
            api = [u for u in self.web.pedidos if u.startswith(sh.API)]
            self.assertEqual(api[-1], url)                    # un error de datos no se reintenta

    def test_sin_migracion(self):
        conn, resumen = self.correr(_Conexion(migrada=False))
        self.assertIsNone(self.excepcion)
        self.assertEqual(conn.sentencias(), [tarea.SQL_HAY_TABLA, SQL_LATIDO])
        self.assertEqual(self.web.pedidos, [])
        self.assertEqual(resumen["fallas"], ["migracion"])
        self.assertEqual(resumen["avisos"], [tarea.AVISO_SIN_TABLA])

    def test_un_detalle_que_falla_no_frena_al_resto(self):
        vigentes = [_vigente(7000 + i, ini=f"{14 + i}/12/2026 06:00") for i in range(5)]
        u = _url(7004, MASHCON)
        detalles = {u: urllib.error.HTTPError(u, 404, "Not Found", {}, io.BytesIO(NO_EXISTE)),   # otra estación
                    _url(7003, MASHCON): OSError("timed out"),
                    _url(7002, MASHCON): _detalle(7002, numero=9999),                          # es de otro aviso
                    _url(7001, MASHCON): b'{"status":true,"data":{"legends":[]}}',             # sin el aviso
                    _url(7000, MASHCON): _detalle(7000)}
        conn, resumen = self.correr(web=_web(vigentes), detalles=detalles)
        self.assertIsNone(self.excepcion)
        self.assertEqual(resumen["fallas"], ["detalle:7004", "detalle:7003", "detalle:7002", "detalle:7001"])
        self.assertEqual(resumen["avisos"], [
            f"detalle 7004 (aviso 7004): ValueError: SENAMHI respondió HTTP 404 a {u}: No existe un aviso hidrológico "
            "con el código 71,162 para esa estación",
            "detalle 7003 (aviso 7003): OSError: timed out",
            "detalle 7002: la página es del aviso 9999, no del 7002; no se guardó",
            "detalle 7001 (aviso 7001): no se entendió la página; no se guardó",
        ])
        self.assertEqual(resumen["detalles"], [7000])
        [[d]] = conn.params(tarea.SQL_DETALLE)
        self.assertEqual((d["ca"], d["valor"], d["umbral_rojo"]), (7000, 30.17, 18.0))
        self.assertTrue(d["significado_rojo"].startswith("Se espera desborde del río"))
        # la lista se escribió igual
        self.assertEqual(len(conn.params(tarea.SQL_AVISO)[0]), RELLENO + 5)

    def test_detalle_incompleto_se_guarda_con_aviso(self):
        conn, resumen = self.correr(web=_web([_vigente(8000)]),
                                    detalles={_url(8000, MASHCON): _detalle(8000, startDate=None)})
        self.assertEqual(resumen["fallas"], [])
        self.assertEqual(resumen["detalles"], [8000])
        self.assertEqual(resumen["avisos"], ["detalle 8000 (aviso 8000): no se encontró inicio "
                                             "(se vuelve a pedir en la próxima corrida)"])
        self.assertIsNone(conn.avisos[8000]["inicio"])
        self.assertEqual(conn.avisos[8000]["valor"], 30.17)

    def test_sin_tiempo_no_se_piden_detalles(self):
        with mock.patch.object(tarea, "PLAZO_S", -1):
            conn, resumen = self.correr(web=_web([_vigente(8000)]))
        self.assertIsNone(self.excepcion)
        self.assertEqual(self.web.pedidos, _lista_urls())
        self.assertEqual(resumen["detalles"], [])
        self.assertIn("detalle 8000: no se pidió", resumen["avisos"][0])
        self.assertEqual(len(conn.params(tarea.SQL_AVISO)[0]), RELLENO + 1)

    def test_sin_estaciones_vigiladas(self):
        conn, resumen = self.correr(_Conexion(vigiladas=[]), web=_web())
        self.assertIsNone(self.excepcion)
        self.assertEqual(self.web.pedidos, _lista_urls())
        self.assertEqual(resumen["vigilados"], [])
        self.assertEqual(resumen["avisos"], ["rio_vigilado no tiene estaciones SENAMHI: ningún aviso tiene prioridad "
                                             "para el detalle"])

    def test_estaciones_con_codigo_nuevo_se_guardan_con_el_viejo(self):
        # Taruca era '472B730C' en la web vieja y la API la publica como '230002'. rio_cauce se armó con la web
        # vieja (estaciones_senamhi '472B730C' y '240102', Enapu Perú) y rio_cauce_senal empareja por ce: si se
        # guardara el código nuevo, el Huallaga y el Amazonas dejarían de encenderse sin ninguna falla.
        conn = _Conexion(cauces=["472B730C", "240102"])
        taruca = _vigente(9000, ce="230002", titulo="INCREMENTO DEL NIVEL DEL RÍO HUALLAGA - ESTACIÓN TARUCA")
        conn, resumen = self.correr(conn, web=_web([taruca], R_2026["data"], R_2025["data"]),
                                    detalles={_url(9000, "230002"): _detalle(9000)})
        self.assertIsNone(self.excepcion)
        self.assertEqual(self.web.pedidos[3:], [_url(9000, "230002")])     # el detalle, con el código de la API
        a = conn.avisos[9000]
        self.assertEqual((a["ce"], a["vigente"], a["valor"]), ("472B730C", True, 30.17))
        self.assertEqual(a["url"], "https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/avisos-hidrologicos/"
                                   "9000?stationCode=230002")
        # los avisos de la muestra de esas estaciones (65908 de Taruca, 70615 de Enapu Perú), igual
        [filas] = conn.params(tarea.SQL_AVISO)
        self.assertEqual({p["ca"]: p["ce"] for p in filas if p["ca"] in (65908, 70615)},
                         {65908: "472B730C", 70615: "240102"})
        self.assertFalse(set(sh.CODIGOS_CAMBIADOS.values()) & {p["ce"] for p in filas})
        # como rio_cauce_senal (h.ce = any (c.estaciones_senamhi), solo vigentes): el Huallaga se enciende
        self.assertEqual([ca for ca, x in conn.avisos.items() if x["vigente"] and x["ce"] in conn.cauces], [9000])
        self.assertEqual((resumen["fallas"], resumen["avisos"]), ([], []))   # sus estaciones tienen avisos

    def test_estaciones_de_los_rios_sin_avisos(self):
        # rio_vigilado: Taruca con el código que se guarda ('472B730C') está bien; con el nuevo ('230002') no se
        # encendería; '123456' no tiene avisos. rio_cauce: una sola nota, con el código nuevo de Enapu Perú
        # ('47252718') y una estación sin avisos ('999998'); '240102' (Enapu, el que se guarda) está bien
        conn = _Conexion(vigiladas=[MASHCON, "472B730C", "230002", "123456"], cauces=["240102", "47252718", "999998"])
        conn, resumen = self.correr(conn, detalles=DETALLES_MUESTRA)
        self.assertIsNone(self.excepcion)
        self.assertEqual(resumen["avisos"], [
            "la estación vigilada 123456 no tiene avisos en los últimos 12 meses (¿SENAMHI cambió su código? ver "
            "fuente.CODIGOS_CAMBIADOS)",
            "la estación vigilada 230002 es el código nuevo de SENAMHI para 472B730C, pero los avisos se guardan con "
            "472B730C (fuente.CODIGOS_CAMBIADOS): poner 472B730C en rio_vigilado.estacion_senamhi; hasta entonces sus "
            "avisos no encienden el río",
            "2 estaciones SENAMHI de rio_cauce no tienen avisos en los últimos 12 meses (¿SENAMHI cambió su código? ver "
            "fuente.CODIGOS_CAMBIADOS): 47252718 (código nuevo de 240102: los avisos se guardan con el viejo), 999998",
        ])
        self.assertEqual(resumen["fallas"], [])                 # solo se anota: se escribe igual
        self.assertIn(tarea.SQL_NO_VIGENTES, conn.sentencias())
        # muchas: se nombran las primeras MAX_CODIGOS_NOTA
        [nota] = tarea.sin_avisos([], set(), {f"9000{i:02d}" for i in range(12)})
        self.assertTrue(nota.startswith("12 estaciones SENAMHI de rio_cauce"), nota)
        self.assertTrue(nota.endswith(": 900000, 900001, 900002, 900003, 900004, 900005, 900006, 900007, 900008, "
                                      "900009 y 2 más"), nota)
        # sin la tabla rio_cauce (migración pendiente) no se la consulta
        conn, resumen = self.correr(_Conexion(cauces=["999998"], hay_cauces=False), detalles=DETALLES_MUESTRA)
        self.assertIsNone(self.excepcion)
        self.assertNotIn(tarea.SQL_CAUCES, conn.sentencias())
        self.assertEqual(resumen["avisos"], [])

    def test_vigentes_ilegibles_no_apagan_ningun_aviso(self):
        # SENAMHI cambia solo el pedido de los vigentes: el historial basta para pasar MIN_FILAS, así que sin esta
        # regla los dos avisos en curso se apagarían en la BD (y saldrían de la web y la app) sin ninguna falla
        previos = {71162: {"vigente": True, "inicio": None, "fin_dia": date(2026, 12, 19)},
                   71148: {"vigente": True, "inicio": None, "fin_dia": date(2026, 12, 20)}}

        def iso(x):
            x["startDate"], x["endDate"] = "2026-12-18T06:00:00-05:00", "2026-12-19T14:00:00-05:00"

        def estacion(x):
            x["station"] = {"code": x.pop("stationCode")}

        def numero(x):
            x["number"] = f"N° {x['number']}"

        casos = ((iso, "id 71162: sin startDate, endDate legibles; id 71148: sin startDate, endDate legibles"),
                 (estacion, "id 71162: sin stationCode legible; id 71148: sin stationCode legible"),
                 (numero, "id 71162: sin number legible; id 71148: sin number legible"))
        for cambio, cuales in casos:
            vigentes = copy.deepcopy(R_VIGENTES["data"])
            for x in vigentes:
                cambio(x)
            web = _web_muestra()
            web[sh.VIGENTES_URL] = _respuesta(vigentes)
            conn, resumen = self.correr(_Conexion(avisos=previos), web=web)
            self.assertIsNone(self.excepcion)
            self.assertNotIn(tarea.SQL_NO_VIGENTES, conn.sentencias())
            self.assertEqual({ca: conn.avisos[ca]["vigente"] for ca in previos}, {71162: True, 71148: True})
            self.assertEqual(resumen["fallas"], ["vigentes_ilegibles"])
            self.assertEqual(resumen["avisos"], [f"la lista de vigentes trae 2 avisos que no se entienden ({cuales}): "
                                                 "¿cambió la API? No se guardaron, no se apagó ningún aviso y las "
                                                 "alertas que no son de un vigente legible se quedan hasta su fin"])
            self.assertEqual((resumen["filas"], resumen["vigentes"]), (FILAS_MUESTRA - 2 + RELLENO, 0))
            self.assertIn(tarea.SQL_AVISO, conn.sentencias())        # el historial se guarda igual
            self.assertEqual(self.web.pedidos, _lista_urls())         # sin vigentes legibles, ningún detalle
        # uno legible y otro no: el legible se guarda y se lee su detalle; no se apaga ninguno
        vigentes = copy.deepcopy(R_VIGENTES["data"])
        vigentes[1]["stationCode"] = None                             # 71148
        vigentes.append("no es un aviso")
        web = _web_muestra()
        web[sh.VIGENTES_URL] = _respuesta(vigentes)
        conn, resumen = self.correr(_Conexion(avisos=previos), web=web, detalles=DETALLES_MUESTRA)
        self.assertEqual(resumen["fallas"], ["vigentes_ilegibles"])
        self.assertIn("trae 2 avisos que no se entienden (id 71148: sin stationCode legible; el 3.º de la lista: no "
                      "es un objeto)", resumen["avisos"][0])
        self.assertNotIn(tarea.SQL_NO_VIGENTES, conn.sentencias())
        self.assertEqual((resumen["vigentes"], resumen["detalles"]), (1, [71162]))
        self.assertTrue(conn.avisos[71148]["vigente"])
        self.assertEqual(conn.avisos[71162]["valor"], 7.44)

    def test_historial_con_avisos_ilegibles_se_anota(self):
        # los del historial ya terminaron: no frenan nada, pero el latido dice cuántos se saltaron
        rotos = [dict(x, endDate="pronto") for x in R_2026["data"][:3]]
        conn, resumen = self.correr(web=_web(R_VIGENTES["data"], rotos + R_2026["data"][3:], R_2025["data"]),
                                    detalles=DETALLES_MUESTRA)
        self.assertIsNone(self.excepcion)
        self.assertEqual(resumen["fallas"], [])
        self.assertEqual(resumen["avisos"], ["3 avisos del historial no se entienden y se saltaron (¿cambió la API?)"])
        self.assertEqual(resumen["filas"], FILAS_MUESTRA - 3 + RELLENO)
        self.assertEqual(conn.params(tarea.SQL_NO_VIGENTES), [([71162, 71148],)])

    def test_lista_lenta_no_escribe(self):
        # SENAMHI colgado: cada pedido de la lista tarda 61 s (con los reintentos de _http) y la lista termina a
        # los 183 s, pasado PLAZO_LISTA_S. La transacción no se abre (el límite de 240 s de la tarea podría
        # cortarla y llevarse el latido): solo el latido, y ningún detalle
        conn, resumen = self.correr(detalles=DETALLES_MUESTRA, segundos=61)
        self.assertIsInstance(self.excepcion, TimeoutError)
        self.assertEqual(conn.sentencias(), PREVIAS + [SQL_LATIDO])
        self.assertEqual(self.web.pedidos, _lista_urls())
        self.assertEqual(resumen["fallas"], ["lista"])
        self.assertEqual(resumen["avisos"], ["lista: la lista tardó 183 s (SENAMHI responde lento; máximo 180 s): no se "
                                             "guardó nada para no pasarse del límite de la tarea; se vuelve a pedir en "
                                             "la próxima corrida"])
        # a los 177 s sí se escribe, pero ya sin detalles (PLAZO_S)
        conn, resumen = self.correr(detalles=DETALLES_MUESTRA, segundos=59)
        self.assertIsNone(self.excepcion)
        self.assertEqual(self.web.pedidos, _lista_urls())
        self.assertIn(tarea.SQL_AVISO, conn.sentencias())
        self.assertEqual((resumen["fallas"], resumen["detalles"]), ([], []))
        self.assertTrue(resumen["avisos"][0].startswith("detalle 71162: no se pidió"), resumen["avisos"])

    def test_vigencia_ambigua_no_apaga_ningun_aviso(self):
        # las dos señales (estar en la lista de vigentes y el status) no coinciden: el aviso se toma como
        # vigente y no se apaga ninguno de los que dejaron de figurar (4000); uno del historial (5000) no es vigente
        previos = {5000: {"vigente": True, "inicio": None, "fin_dia": date(2026, 12, 18)},
                   4000: {"vigente": True, "inicio": None, "fin_dia": date(2026, 12, 18)}}
        casos = (([_item(6000, status="En evaluación")], []),     # en la lista de vigentes con un status desconocido
                 ([_item(6000, status="Finalizado")], []),        # en la lista de vigentes pero "Finalizado"
                 ([], [_vigente(6000)]),                          # "Vigente" en el historial
                 ([_vigente(6000)], [_item(6000)]))               # en las dos listas
        for vigentes, historial in casos:
            conn = _Conexion(avisos=previos)
            conn, resumen = self.correr(conn, web=_web(vigentes, [_item(5000)] + historial),
                                        detalles={_url(6000, MASHCON): _detalle(6000)})
            self.assertIsNone(self.excepcion)
            self.assertEqual(resumen["fallas"], ["vigente_ambiguo"])
            self.assertIn("vigencia ambigua en 1 avisos (N.º 6000)", resumen["avisos"][0])
            self.assertNotIn(tarea.SQL_NO_VIGENTES, conn.sentencias())
            self.assertTrue(conn.avisos[4000]["vigente"])        # no se apagó
            self.assertFalse(conn.avisos[5000]["vigente"])       # el historial lo da finalizado
            self.assertTrue(conn.avisos[6000]["vigente"])
            self.assertEqual(resumen["detalles"], [6000])          # y se leyó su detalle
        # cancelado no es vigente ni ambiguo
        conn, resumen = self.correr(web=_web([_item(7000, status="Cancelado")]))
        self.assertEqual(resumen["fallas"], [])
        self.assertFalse(conn.avisos[7000]["vigente"])
        self.assertEqual(conn.params(tarea.SQL_NO_VIGENTES), [([],)])

    def test_detalle_viejo_se_vuelve_a_leer(self):
        # ya tienen detalle: 6000 terminaba el 18-12 y la lista ahora dice 20-12; 6001 pasó de amarillo a
        # naranja; 6002 no cambió
        fin_18 = datetime(2026, 12, 18, 16, tzinfo=HORA_PERU)
        ya = {ca: {"vigente": True, "inicio": datetime(2026, 12, 17, 6, tzinfo=HORA_PERU), "fin": fin_18, "nivel": 2,
                   "emision": datetime(2026, 12, 17, 7, tzinfo=HORA_PERU), "fin_dia": date(2026, 12, 18)}
              for ca in (6000, 6001, 6002)}
        conn = _Conexion(avisos=ya)
        web = _web([_vigente(6000, fin="20/12/2026 18:00"), _vigente(6001, nivel=3), _vigente(6002)])
        extendido = _detalle(6000, fin="domingo, 20 de diciembre de 2026 a las 18:00 horas")
        conn, resumen = self.correr(conn, web=web, detalles={_url(6000, MASHCON): extendido,
                                                             _url(6001, MASHCON): _detalle(6001, nivel=3)})
        self.assertIsNone(self.excepcion)
        self.assertEqual(self.web.pedidos, _lista_urls() + [_url(6001, MASHCON), _url(6000, MASHCON)])
        self.assertEqual(sorted(resumen["detalles"]), [6000, 6001])
        self.assertEqual(conn.avisos[6000]["fin"], datetime(2026, 12, 20, 18, tzinfo=HORA_PERU))
        self.assertEqual(conn.avisos[6001]["nivel"], 3)
        self.assertEqual(conn.avisos[6002]["fin"], fin_18)
        self.assertIn("detalle 6000 (aviso 6000): se vuelve a leer (la lista cambió su fin o su nivel)",
                      resumen["avisos"])
        # la corrida siguiente ya no los pide
        self.correr(conn, web=web)
        self.assertEqual(self.web.pedidos, _lista_urls())

    def test_nivel_del_detalle_completa_la_lista(self):
        # la lista dice "Sin nivel" (pasa con 65908 y 66491), el detalle trae el nivel del aviso
        web = _web([_vigente(8000, nivel=0)])
        conn, resumen = self.correr(web=web, detalles={_url(8000, MASHCON): _detalle(8000)})
        self.assertIsNone(self.excepcion)
        self.assertEqual(conn.avisos[8000]["nivel"], 4)
        # la corrida siguiente (la lista sigue sin nivel) no lo borra
        self.correr(conn, web=web)
        self.assertEqual(conn.avisos[8000]["nivel"], 4)
        # si la lista trae nivel, manda la lista
        conn, _ = self.correr(web=_web([_vigente(8001, nivel=3)]), detalles={_url(8001, MASHCON): _detalle(8001)})
        self.assertEqual(conn.avisos[8001]["nivel"], 3)

    def test_detalle_que_no_cuadra_con_la_lista(self):
        # el fin del detalle es de otro día que el de la lista, y el caudal leído es 16 veces el umbral
        raro = _detalle(8000, fin="sábado, 19 de diciembre de 2026 a las 04:00 horas", lastHourValue="301.7")
        conn, resumen = self.correr(web=_web([_vigente(8000)]), detalles={_url(8000, MASHCON): raro})
        self.assertIsNone(self.excepcion)
        self.assertEqual(resumen["fallas"], [])
        self.assertEqual(resumen["avisos"], [
            "detalle 8000 (aviso 8000): su fin (19-12-2026 04:00) no es del día que da la lista (18-12-2026); "
            "no se guardó el fin",
            "detalle 8000 (aviso 8000): el valor 301.7 es más de 10 veces el umbral rojo 18 (¿lectura equivocada?); "
            "no se guardaron",
        ])
        a = conn.avisos[8000]
        self.assertEqual((a["fin"], a["valor"], a["umbral_rojo"]), (None, None, None))
        self.assertIsNotNone(a["inicio"])                 # lo demás sí se guarda
        self.assertTrue(a["areas"].startswith("Las potenciales áreas de afectación"))
        # sin fin no se vuelve a pedir cada hora (la vista usa fin_dia)
        self.correr(conn, web=_web([_vigente(8000)]))
        self.assertEqual(self.web.pedidos, _lista_urls())

    def test_hoy_es_el_de_lima(self):
        # 03:00 UTC del 01-01-2027 son las 22:00 del 31-12-2026 en Lima: la purga cuenta desde el 31-12 y se
        # piden los historiales de 2026 y 2025
        ahora = datetime(2027, 1, 1, 3, 0, tzinfo=timezone.utc)
        conn, _ = self.correr(web=_web(ahora=ahora), ahora=ahora)
        self.assertEqual(self.web.pedidos, _lista_urls(2026))
        self.assertEqual(conn.params(tarea.SQL_PURGA), [(date(2026, 12, 31) - timedelta(days=400),)])
        # dos horas después ya es 2027 en Lima: el de 2027 (vacío todavía) y el de 2026, que sostiene los 12 meses
        ahora = datetime(2027, 1, 1, 5, 0, tzinfo=timezone.utc)
        conn, resumen = self.correr(web=_web([], [], R_2026["data"], ahora=ahora), ahora=ahora)
        self.assertEqual(self.web.pedidos, _lista_urls(2027))
        self.assertEqual(resumen["filas"], 226 + RELLENO)    # todos los de la muestra de 2026 terminaron en 2026
        self.assertEqual(resumen["fallas"], [])

    # --- alertas 'aviso_hidro' ---

    def test_alertas_de_los_avisos_en_curso(self):
        conn, resumen = self.correr(detalles=DETALLES_MUESTRA)
        self.assertEqual(resumen["alertas"], 2)
        self.assertEqual(conn.params(tarea.SQL_BORRAR_ALERTAS), [None])
        self.assertNotIn(tarea.SQL_DEPTO_ESTACION, conn.sentencias())     # la API trae el departamento
        a = {x["referencia"]: x for x in conn.alertas}
        self.assertEqual(a["SENAMHI hidro N.º 1935"], {
            "referencia": "SENAMHI hidro N.º 1935", "zona": "Huánuco", "nivel": "aviso",
            "detalle": "SENAMHI emitió un aviso hidrológico amarillo por crecida del río Pachitea (estación Puerto "
                       "Inca). Registró 7.44 m (umbral rojo: 9.6 m). Las potenciales áreas de afectación serían los "
                       "centros poblados de PUERTO INCA, CHURUYACU, YUYAPICHIS, TOURNAVISTA, EL BOSQUE, SAN PEDRO DE "
                       "BAÑOS, SHEBONYA, PUERTO SIRA, BUENA VISTA, SAN JUAN, NUEVO MONTERRICO, TRECE TIROS, VILLA "
                       "FUERTE, PLAYA ALTA, LOS OLIVOS y PINTOYACU.",
            "valor": 7.44, "umbral": 9.6, "lat": -9.384, "lon": -74.968, "estaciones": [PACHITEA],
            "desde": None, "hasta": datetime(2026, 12, 19, 14, tzinfo=HORA_PERU),
            "ciudad_lat": -9.9306, "ciudad_lon": -76.2422,
        })
        r = a["SENAMHI hidro N.º 1924"]
        self.assertEqual((r["zona"], r["nivel"], r["valor"], r["umbral"], r["lat"], r["lon"], r["hasta"]),
                         ("Loreto", "aviso", 128.16, 129.22, -5.041, -73.84, datetime(2026, 12, 20, 17, tzinfo=HORA_PERU)))
        self.assertTrue(r["detalle"].startswith("SENAMHI emitió un aviso hidrológico amarillo por crecida del río "
                                                "Ucayali (estación Requena). Registró 128.16 m.s.n.m (umbral rojo: "
                                                "129.22 m.s.n.m)."), r["detalle"])
        # la corrida siguiente (sin detalles nuevos) las vuelve a escribir igual, con lo guardado en la BD
        antes = list(conn.alertas)
        _, resumen = self.correr(conn)
        self.assertEqual((resumen["alertas"], conn.alertas), (2, antes))
        # cuando el aviso termina (sale de la lista de vigentes), su alerta se va con él
        web = _web_muestra()
        web[sh.VIGENTES_URL] = _respuesta([x for x in R_VIGENTES["data"] if x["id"] != 71162])
        _, resumen = self.correr(conn, web=web)
        self.assertEqual(resumen["alertas"], 1)
        self.assertEqual([x["referencia"] for x in conn.alertas], ["SENAMHI hidro N.º 1924"])

    def _alertas(self, *vigentes, detalles=None, **kw):
        """Corre la tarea con estos vigentes (avisos armados) y devuelve {ca: alerta} (ca por la referencia)."""
        conn, resumen = self.correr(web=_web(list(vigentes)), detalles=detalles or {}, **kw)
        self.assertIsNone(self.excepcion)
        return {int(x["referencia"].rsplit(" ", 1)[1]): x for x in conn.alertas}, conn, resumen

    def test_nivel_de_la_alerta_por_sentido(self):
        hasta_19 = {"fin": "19/12/2026 16:00"}
        fin_19 = FIN_19
        situacion_nivel = "SITUACIÓN ACTUAL DEL NIVEL DEL RÍO MASHCÓN - ESTACIÓN MASHCÓN"
        neutra = copy.deepcopy(D_MASHCON)
        for ley in neutra["data"]["legends"]:
            ley["danger"] = "Indica condiciones del río con tendencia en su nivel."
        vigentes = [
            _vigente(1, nivel=2, **hasta_19), _vigente(2, nivel=3, **hasta_19), _vigente(3, nivel=4, **hasta_19),
            _vigente(4, nivel=3, titulo=situacion_nivel, **hasta_19),       # leyenda neutra: indeterminado
            _vigente(5, nivel=2, titulo=situacion_nivel, **hasta_19),       # indeterminado amarillo: también 'aviso'
            _vigente(6, nivel=4, titulo=situacion_nivel, **hasta_19),       # leyenda de vaciante: descenso
            _vigente(7, nivel=3, titulo="DESCENSO DEL NIVEL DEL RÍO MASHCÓN - ESTACIÓN MASHCÓN", **hasta_19),
            _vigente(8, nivel=4, titulo=situacion_nivel, **hasta_19),       # indeterminado rojo: 'aviso' como tope
        ]
        detalles = {_url(ca, MASHCON): _detalle(ca, nivel=nivel, fin=fin_19) for ca, nivel in ((1, 2), (2, 3), (3, 4))}
        detalles[_url(4, MASHCON)] = _detalle(4, nivel=3, fin=fin_19, base=neutra)
        detalles[_url(5, MASHCON)] = _detalle(5, nivel=2, fin=fin_19, base=neutra)
        detalles[_url(6, MASHCON)] = _detalle(6, nivel=4, fin=fin_19, base=D_ENAPU)
        detalles[_url(7, MASHCON)] = _detalle(7, nivel=3, fin=fin_19)
        detalles[_url(8, MASHCON)] = _detalle(8, nivel=4, fin=fin_19, base=neutra)
        alertas, conn, resumen = self._alertas(*vigentes, detalles=detalles)
        # un indeterminado de cualquier color da su alerta con nivel 'aviso' (la zona del río queda en atentos en la
        # web y en titular.py; en la app, el amarillo desde su cambio de diciembre de 2026); los de descenso siguen
        # sin alerta
        self.assertEqual({ca: a["nivel"] for ca, a in alertas.items()},
                         {1: "aviso", 2: "alerta", 3: "emergencia", 4: "aviso", 5: "aviso", 8: "aviso"})
        self.assertFalse({6, 7} & set(alertas))
        self.assertEqual({ca: conn.avisos[ca]["sentido"] for ca in range(1, 9)},
                         {1: "crecida", 2: "crecida", 3: "crecida", 4: "indeterminado", 5: "indeterminado",
                          6: "descenso", 7: "descenso", 8: "indeterminado"})
        self.assertEqual(resumen["indeterminados"], [4, 5, 8])
        self.assertTrue(alertas[4]["detalle"].startswith(
            "SENAMHI emitió un aviso hidrológico naranja para el río Mashcón (estación Mashcón); no indica si es crecida "
            "o descenso. Registró 30.17 m3/s (umbral rojo: 18 m3/s). Las potenciales áreas"), alertas[4]["detalle"])
        self.assertTrue(alertas[5]["detalle"].startswith(
            "SENAMHI emitió un aviso hidrológico amarillo para el río Mashcón (estación Mashcón); no indica si es crecida "
            "o descenso. Registró 30.17 m3/s (umbral rojo: 18 m3/s). Las potenciales áreas"), alertas[5]["detalle"])
        self.assertTrue(alertas[8]["detalle"].startswith(
            "SENAMHI emitió un aviso hidrológico rojo para el río Mashcón (estación Mashcón); no indica si es crecida "
            "o descenso. Registró 30.17 m3/s (umbral rojo: 18 m3/s). Las potenciales áreas"), alertas[8]["detalle"])
        # el rojo dice además qué significa ese nivel; el amarillo y el naranja no
        self.assertIn("Se espera desborde del río", alertas[3]["detalle"])
        for ca in (1, 2):
            self.assertNotIn("Se espera desborde del río", alertas[ca]["detalle"])
        # sin sentido conocido, igual: el rojo termina con su leyenda (aquí la neutra) y el amarillo y el naranja no
        # la traen
        self.assertTrue(alertas[8]["detalle"].endswith(". Indica condiciones del río con tendencia en su nivel."),
                        alertas[8]["detalle"])
        for ca in (4, 5):
            self.assertNotIn("Indica condiciones del río", alertas[ca]["detalle"])
        self.assertTrue(alertas[3]["detalle"].startswith("SENAMHI emitió un aviso hidrológico rojo por crecida del río "
                                                         "Mashcón (estación Mashcón). Registró 30.17 m3/s (umbral "
                                                         "rojo: 18 m3/s). Las potenciales áreas"), alertas[3]["detalle"])
        for a in alertas.values():
            self.assertLessEqual(len(a["detalle"]), tarea.MAX_DETALLE_ALERTA)
            self.assertEqual((a["zona"], a["lat"], a["lon"], a["estaciones"]), ("Cajamarca", None, None, [MASHCON]))
            self.assertEqual(a["hasta"], datetime(2026, 12, 19, 16, tzinfo=HORA_PERU))
        self.assertEqual(resumen["alertas"], 6)

    def test_situacion_actual_del_caudal_es_crecida(self):
        # sin detalle (no hubo tiempo), el trigger ya lo deja en crecida: alerta con su nivel
        caudal = _vigente(8, nivel=3, fin="19/12/2026 16:00",
                          titulo="SITUACIÓN ACTUAL DEL CAUDAL DEL RÍO MASHCÓN - ESTACIÓN MASHCÓN")
        with mock.patch.object(tarea, "PLAZO_S", -1):
            alertas, conn, resumen = self._alertas(caudal)
        self.assertEqual(conn.avisos[8]["sentido"], "crecida")
        self.assertEqual(alertas[8]["nivel"], "alerta")
        self.assertEqual((alertas[8]["valor"], alertas[8]["umbral"]), (None, None))     # sin detalle, sin valores
        self.assertEqual(alertas[8]["detalle"], "SENAMHI emitió un aviso hidrológico naranja por crecida del río "
                                                "Mashcón (estación Mashcón).")
        self.assertEqual(resumen["indeterminados"], [])
        # con un detalle cuya leyenda no lo aclara, igual (se anota); con leyenda de vaciante, descenso y sin alerta
        neutra = copy.deepcopy(D_MASHCON)
        for ley in neutra["data"]["legends"]:
            ley["danger"] = "Indica condiciones del río con tendencia en su nivel."
        fin_19 = FIN_19
        alertas, conn, resumen = self._alertas(caudal, detalles={_url(8, MASHCON): _detalle(8, nivel=3, fin=fin_19,
                                                                                              base=neutra)})
        self.assertEqual((conn.avisos[8]["sentido"], alertas[8]["nivel"]), ("crecida", "alerta"))
        self.assertEqual(resumen["avisos"], ["detalle 8 (aviso 8): la leyenda no dice si es crecida o vaciante; queda "
                                             "crecida por el título (SITUACIÓN ACTUAL DEL CAUDAL); SENAMHI marca "
                                             "tendencia de crecida"])
        [[d]] = conn.params(tarea.SQL_DETALLE)
        self.assertEqual(d["sentido"], "crecida")
        alertas, conn, _ = self._alertas(caudal, detalles={_url(8, MASHCON): _detalle(8, nivel=3, fin=fin_19,
                                                                                       base=D_ENAPU)})
        self.assertEqual((conn.avisos[8]["sentido"], alertas), ("descenso", {}))

    def test_hasta_y_desde_de_la_alerta(self):
        # 1: ya terminó a las 16:00 (son las 18:30) aunque la lista lo siga dando vigente; 2: empieza mañana
        terminado = _vigente(1)
        manana = _vigente(2, ini="19/12/2026 06:00", fin="20/12/2026 06:00")
        alertas, _, resumen = self._alertas(terminado, manana)
        self.assertEqual(list(alertas), [2])
        self.assertEqual((alertas[2]["desde"], alertas[2]["hasta"]),
                         (datetime(2026, 12, 19, 6, tzinfo=HORA_PERU), datetime(2026, 12, 20, 6, tzinfo=HORA_PERU)))
        self.assertEqual(resumen["alertas"], 1)
        # sin la hora del fin en la lista: el del detalle; sin ninguno, el final de su día en Lima
        f = sh.FilaAviso(ca=1, ce=MASHCON, ce_api=MASHCON, numero=1, titulo="INCREMENTO DEL CAUDAL", nivel=2,
                         sentido="crecida", inicio_dia=date(2026, 12, 18), fin_dia=date(2026, 12, 19), duracion_h=None,
                         vigente=True)
        self.assertEqual(tarea.fin_oficial(f), datetime(2026, 12, 20, 0, 0, tzinfo=HORA_PERU))
        detalle = datetime(2026, 12, 19, 9, tzinfo=HORA_PERU)
        self.assertEqual(tarea.fin_oficial(f, detalle), detalle)
        lista = datetime(2026, 12, 19, 18, tzinfo=HORA_PERU)
        self.assertEqual(tarea.fin_oficial(replace(f, fin=lista), detalle), lista)

    def test_departamento_de_respaldo(self):
        sin_depto = [_vigente(ca, fin="19/12/2026 16:00") for ca in (1, 2, 3, 4)]
        for x in sin_depto:
            x["department"] = None
        sin_depto[1]["department"] = "PROV. CONST. DEL CALLAO"           # alias de la API
        sin_depto[2]["stationCode"] = "230002"                            # Taruca: se guarda como 472B730C
        sin_depto[3]["stationCode"] = "777777"                            # nadie sabe dónde está
        detalles = {_url(ca, x["stationCode"]): _detalle(ca, fin=FIN_19) for ca, x in enumerate(sin_depto, 1)}
        conn = _Conexion(estaciones={MASHCON: "Cajamarca"}, cauces_depto={"472B730C": "San Martín, Huánuco"})
        conn, resumen = self.correr(conn, web=_web(sin_depto), detalles=detalles)
        alertas = {int(x["referencia"].rsplit(" ", 1)[1]): x for x in conn.alertas}
        self.assertEqual({ca: a["zona"] for ca, a in alertas.items()}, {1: "Cajamarca", 2: "Callao", 3: "San Martín"})
        self.assertEqual(alertas[2]["ciudad_lat"], -12.0566)
        self.assertEqual(alertas[3]["estaciones"], ["230002", "472B730C"])      # para el punto y rio_cauce
        # se pregunta por los códigos de los que no traen departamento, los dos de cada estación
        [(codigos,)] = conn.params(tarea.SQL_DEPTO_ESTACION)
        self.assertEqual(codigos, ["220213", "230002", "472B730C", "777777"])
        self.assertEqual(conn.params(tarea.SQL_DEPTO_CAUCE), [(codigos,)])
        self.assertEqual(resumen["alertas"], 3)
        self.assertEqual(resumen["avisos"], ["aviso hidrológico N.º 4 (ca 4, estación 777777): sin departamento (ni en "
                                             "la API, ni en estacion, ni en rio_cauce); no se escribió su alerta"])
        self.assertEqual(resumen["fallas"], [])
        # sin la tabla rio_cauce: no se la consulta y en_capital solo mira la distancia a la ciudad
        conn = _Conexion(estaciones={MASHCON: "Cajamarca"}, hay_cauces=False)
        conn, resumen = self.correr(conn, web=_web(sin_depto), detalles=detalles)
        self.assertNotIn(tarea.SQL_DEPTO_CAUCE, conn.sentencias())
        self.assertIn(tarea.SQL_ALERTA_HIDRO_SIN_CAUCES, conn.sentencias())
        self.assertNotIn(tarea.SQL_ALERTA_HIDRO, conn.sentencias())
        self.assertEqual(sorted(x["zona"] for x in conn.alertas), ["Cajamarca", "Callao"])

    def test_referencia_con_el_anio_si_se_repite_el_numero(self):
        # la numeración vuelve a 1 cada año: dos avisos en curso con el mismo N.º llevan el año de su emisión
        viejo = _vigente(100, numero=5, ini="30/12/2025 06:00", fin="19/12/2026 16:00")
        nuevo = _vigente(200, numero=5, ini="18/12/2026 06:00", fin="19/12/2026 16:00")
        otro = _vigente(300, numero=6, fin="19/12/2026 16:00")
        conn, _ = self.correr(web=_web([viejo, nuevo, otro]))
        self.assertEqual(sorted(x["referencia"] for x in conn.alertas),
                         ["SENAMHI hidro N.º 5 de 2025", "SENAMHI hidro N.º 5 de 2026", "SENAMHI hidro N.º 6"])

    def test_alertas_con_vigencia_ambigua(self):
        # Hallazgo: con un aviso de vigencia ambigua (un status nuevo, 'En evaluación') no se escribía ninguna alerta,
        # ni la de esa crecida, que se toma como vigente. Si SENAMHI dejaba ese status, ninguna crecida llegaba a
        # alerta hasta cambiar el código. Ahora se reescriben todas: la lista se leyó entera.
        previa = {"referencia": "SENAMHI hidro N.º 1", "zona": "Cajamarca", "nivel": "alerta"}
        conn = _Conexion(alertas=[previa])
        conn, resumen = self.correr(conn, web=_web([_item(6000, status="En evaluación", fin="19/12/2026 16:00")]),
                                    detalles={_url(6000, MASHCON): _detalle(6000, fin=FIN_19)})
        self.assertEqual(resumen["fallas"], ["vigente_ambiguo"])
        self.assertNotIn(tarea.SQL_NO_VIGENTES, conn.sentencias())     # no se apaga ningún aviso...
        self.assertEqual(conn.params(tarea.SQL_BORRAR_ALERTAS), [None])  # ...pero las alertas se reescriben
        self.assertEqual(resumen["alertas"], 1)
        [a] = conn.alertas
        self.assertEqual((a["referencia"], a["zona"], a["nivel"], a["hasta"]),
                         ("SENAMHI hidro N.º 6000", "Cajamarca", "aviso", datetime(2026, 12, 19, 16, tzinfo=HORA_PERU)))

    def test_alertas_con_vigentes_ilegibles(self):
        # Un vigente que no se entiende (71148, sin código de estación) puede seguir en curso: su alerta de antes se
        # queda hasta su fin. El legible (71162, la crecida del Pachitea) sí se reescribe: antes no se escribía
        # ninguna alerta mientras la lista de vigentes trajera un aviso ilegible.
        de_71148 = {"referencia": "SENAMHI hidro N.º 1924", "zona": "Loreto", "nivel": "aviso"}
        vieja_71162 = {"referencia": "SENAMHI hidro N.º 1935", "zona": "Huánuco", "nivel": "alerta"}
        vieja_con_anio = {"referencia": "SENAMHI hidro N.º 1935 de 2026", "zona": "Huánuco", "nivel": "alerta"}
        conn = _Conexion(alertas=[de_71148, vieja_71162, vieja_con_anio])
        vigentes = copy.deepcopy(R_VIGENTES["data"])
        vigentes[1]["stationCode"] = None                             # 71148
        web = _web_muestra()
        web[sh.VIGENTES_URL] = _respuesta(vigentes)
        conn, resumen = self.correr(conn, web=web, detalles=DETALLES_MUESTRA)
        self.assertEqual((resumen["fallas"], resumen["alertas"]), (["vigentes_ilegibles"], 1))
        self.assertNotIn(tarea.SQL_BORRAR_ALERTAS, conn.sentencias())
        self.assertEqual(conn.params(tarea.SQL_BORRAR_ALERTAS_DE),
                         [(["SENAMHI hidro N.º 1935", "SENAMHI hidro N.º 1935 de 2026"],)])
        self.assertEqual([(a["referencia"], a["nivel"]) for a in conn.alertas],
                         [("SENAMHI hidro N.º 1924", "aviso"), ("SENAMHI hidro N.º 1935", "aviso")])
        # un vigente legible que ya no da alerta (pasó a descenso) pierde la suya; la del ilegible sigue
        con_descenso = copy.deepcopy(vigentes)
        con_descenso[0]["title"] = "DESCENSO DEL NIVEL DEL RÍO PACHITEA - ESTACIÓN PUERTO INCA"
        web[sh.VIGENTES_URL] = _respuesta(con_descenso)
        conn, resumen = self.correr(conn, web=web)
        self.assertEqual(resumen["alertas"], 0)
        self.assertEqual([a["referencia"] for a in conn.alertas], ["SENAMHI hidro N.º 1924"])
        # todos ilegibles: no hay qué reescribir y nada se borra
        for x in con_descenso:
            x["stationCode"] = None
        web[sh.VIGENTES_URL] = _respuesta(con_descenso)
        conn, resumen = self.correr(conn, web=web)
        self.assertEqual(resumen["alertas"], 0)
        self.assertNotIn(tarea.SQL_BORRAR_ALERTAS_DE, conn.sentencias())
        self.assertEqual([a["referencia"] for a in conn.alertas], ["SENAMHI hidro N.º 1924"])

    def test_alertas_sin_lista_no_se_tocan(self):
        previa = {"referencia": "SENAMHI hidro N.º 1", "zona": "Cajamarca", "nivel": "alerta"}
        conn = _Conexion(alertas=[previa])
        # la lista caída no abre la transacción: no se tocan
        web = _web_muestra()
        web[sh.VIGENTES_URL] = OSError("timed out")
        conn, resumen = self.correr(conn, web=web)
        self.assertEqual((resumen["alertas"], conn.alertas), (None, [previa]))
        # con la lista entera se reescriben: sin avisos en curso, ninguna
        conn, resumen = self.correr(conn, web=_web())
        self.assertEqual((resumen["alertas"], conn.alertas), (0, []))
        self.assertEqual(conn.params(tarea.SQL_BORRAR_ALERTAS), [None])
        self.assertNotIn(tarea.SQL_EN_CURSO, conn.sentencias())       # nada vigente que leer

    def test_detalles_por_nivel(self):
        # sin vigiladas: primero los rojos y naranjas (su sentido y su valor van a la alerta), después los más nuevos
        vigentes = [_vigente(1, nivel=2, ini="18/12/2026 06:00"), _vigente(2, nivel=4, ini="10/12/2026 06:00"),
                    _vigente(3, nivel=3, ini="12/12/2026 06:00"), _vigente(4, nivel=2, ini="17/12/2026 06:00"),
                    _vigente(5, nivel=3, ini="13/12/2026 06:00")]
        with mock.patch.object(tarea, "MAX_DETALLES", 4):
            _, resumen = self.correr(_Conexion(vigiladas=[]), web=_web(vigentes),
                                     detalles={_url(ca, MASHCON): _detalle(ca) for ca in range(1, 6)})
        self.assertEqual(resumen["detalles"], [2, 5, 3, 1])
        # una estación vigilada sigue primero, aunque sea amarilla
        with mock.patch.object(tarea, "MAX_DETALLES", 4):
            _, resumen = self.correr(_Conexion(vigiladas=[NAPO]),
                                     web=_web(vigentes + [_vigente(6, ce=NAPO, nivel=2, ini="01/12/2026 06:00")]),
                                     detalles={**{_url(ca, MASHCON): _detalle(ca) for ca in range(1, 6)},
                                               _url(6, NAPO): _detalle(6)})
        self.assertEqual(resumen["detalles"], [6, 2, 5, 3])

    def test_departamentos_de_la_muestra(self):
        # todos los departamentos que trae la lista (en mayúsculas y sin tildes) tienen su ciudad de referencia
        filas = sh.parsear_lista(sh.Lista(vigentes=R_VIGENTES["data"], historial={2026: R_2026["data"],
                                                                                  2025: R_2025["data"]}), HOY)
        nombres = {f.departamento for f in filas}
        self.assertEqual(len(nombres), 17)
        self.assertTrue(all(tarea.departamento(n) in tarea.CIUDAD_REFERENCIA for n in nombres), nombres)
        self.assertEqual([tarea.departamento(n) for n in ("SAN MARTIN", "MADRE DE DIOS", "LIMA METROPOLITANA", None, "")],
                         ["San Martín", "Madre de Dios", "Lima", None, None])

    def test_latido_tiene_sus_claves(self):
        claves = ["via", "filas", "vigentes", "vigilados", "detalles", "indeterminados", "purgados", "alertas", "fallas",
                  "avisos", "atribucion"]
        _, resumen = self.correr(detalles=DETALLES_MUESTRA)
        self.assertEqual(list(resumen), claves)
        _, resumen = self.correr(_Conexion(migrada=False))
        self.assertEqual(list(resumen), claves)


AHORA_CAPA = datetime(2026, 12, 21, 19, 10, tzinfo=timezone.utc)   # 14:10 de Lima, 8 min después de las capas
ROJO_EXTENDIDO = sh.LEYENDAS[2][2][4]
FIN_71148 = datetime(2026, 12, 20, 17, tzinfo=HORA_PERU)   # el fin guardado en la BD; SENAMHI lo extendió al 23-12
# Lo que había en la BD el 21-12-2026 (leído por PostgREST): 71148 con el fin vencido (extendido) y 71162, que ya terminó.
GUARDADOS = {
    71148: {"ce": REQUENA, "numero": 1924, "titulo": "INCREMENTO DEL NIVEL DEL RÍO UCAYALI - ESTACIÓN REQUENA",
            "nivel": 2, "sentido": "crecida", "vigente": True, "inicio_dia": date(2026, 12, 14),
            "fin_dia": date(2026, 12, 20), "duracion_h": 155, "inicio": datetime(2026, 12, 14, 6, tzinfo=HORA_PERU),
            "fin": FIN_71148, "emision": datetime(2026, 12, 14, 7, 10, tzinfo=HORA_PERU), "valor": 128.16,
            "unidad": "m.s.n.m", "umbral_rojo": 129.22, "areas": None, "significado_rojo": ROJO_EXTENDIDO},
    71162: {"ce": PACHITEA, "numero": 1935, "titulo": "SITUACIÓN ACTUAL DEL NIVEL DEL RÍO PACHITEA - ESTACIÓN PUERTO INCA",
            "nivel": 2, "sentido": "crecida", "vigente": True, "inicio_dia": date(2026, 12, 18),
            "fin_dia": date(2026, 12, 19), "duracion_h": 32, "inicio": datetime(2026, 12, 18, 6, tzinfo=HORA_PERU),
            "fin": datetime(2026, 12, 19, 14, tzinfo=HORA_PERU), "emision": datetime(2026, 12, 18, 7, 58, tzinfo=HORA_PERU),
            "valor": 7.44, "unidad": "m", "umbral_rojo": 9.6, "areas": None, "significado_rojo": sh.LEYENDAS[0][2][4]},
}
# Un aviso rojo armado para las pruebas: guardado con la API (fin del 23-12 a las 18:00) y que la capa del 21-12
# no trae, con su alerta.
FIN_1950 = datetime(2026, 12, 23, 18, tzinfo=HORA_PERU)
ROJO_1950 = {"ce": NAPO, "numero": 1950, "titulo": "INCREMENTO DEL NIVEL DEL RÍO NAPO - ESTACIÓN BELLAVISTA",
             "nivel": 4, "sentido": "crecida", "vigente": True, "inicio_dia": date(2026, 12, 20),
             "fin_dia": date(2026, 12, 23), "duracion_h": 84, "inicio": datetime(2026, 12, 20, 6, tzinfo=HORA_PERU),
             "fin": FIN_1950, "emision": datetime(2026, 12, 20, 7, tzinfo=HORA_PERU), "valor": 90.1,
             "unidad": "m.s.n.m", "umbral_rojo": 89.0, "areas": None, "significado_rojo": sh.LEYENDAS[0][2][4]}
ALERTA_1950 = {"referencia": "SENAMHI hidro N.º 1950", "zona": "Loreto", "nivel": "emergencia", "hasta": FIN_1950}
# La red hidrométrica guardada (hidro_senamhi_estacion: las 144 de la API con su coordenada)
RED = {e.codigo: (None, e.lat, e.lon) for e in red_hidro.parse_estaciones(
    (MUESTRAS / "senamhi_api_hidrometria_estaciones.json").read_bytes())[0]}


class TestRespaldo(_ConTarea):
    """La lista de la API caída (como desde Railway) y la capa de avisos del GeoServer respondiendo."""

    def respaldo(self, conn=None, capas=None, ahora=AHORA_CAPA, lista=OSError("timed out"), **kw):
        web = {**_web(ahora=ahora), **CAPAS, **(capas or {})}
        if lista is not None:
            web[sh.VIGENTES_URL] = lista
        return self.correr(conn or _Conexion(avisos=GUARDADOS, red=RED), web=web, ahora=ahora, **kw)

    def test_los_vigentes_de_la_capa_sin_falla(self):
        conn, resumen = self.respaldo(_Conexion(vigiladas=[MASHCON, REQUENA], avisos=GUARDADOS, red=RED))
        self.assertIsNone(self.excepcion)
        self.assertEqual(self.web.pedidos, [sh.VIGENTES_URL] * _http.INTENTOS + [sh.CAPA_URL, URL_RED])
        self.assertEqual(self.pausas, 0)                  # ni historial ni detalles
        self.assertEqual(conn.sentencias(), PREVIAS + [tarea.SQL_HAY_RED, tarea.SQL_RED, tarea.SQL_CANDADO,
                                                       tarea.SQL_AVISO_CAPA, tarea.SQL_SIGUEN, tarea.SQL_NO_VIGENTES,
                                                       tarea.SQL_EN_CURSO,
                                                       tarea.SQL_BORRAR_ALERTAS, tarea.SQL_ALERTA_HIDRO, SQL_LATIDO])
        self.assertEqual({k: v for k, v in resumen.items() if k != "avisos"}, {
            "via": "geoserver", "filas": 2, "vigentes": 2,
            "vigilados": [{"ce": REQUENA, "numero": 1924, "nivel": 2, "vigente": True, "fin_dia": None}],
            "detalles": [], "indeterminados": [], "purgados": None, "alertas": 2, "fallas": [], "atribucion": ATRIBUCION})
        self.assertEqual(resumen["avisos"], [
            "lista: OSError: timed out; se usó la capa g_dbphisis:aviso_hidro_pub del GeoServer: solo los avisos "
            "vigentes, sin fecha de fin, valor medido ni áreas (rigen mientras la capa los liste)",
            "respaldo: la red hidrométrica del GeoServer está al día (145 estaciones, 75 con una lectura de 3 h o menos)"])
        nuevo, extendido, terminado = conn.avisos[71176], conn.avisos[71148], conn.avisos[71162]
        # el nuevo: con su inicio, sin fin ni emisión, y crecida por la leyenda de su juego (el título no lo dice)
        self.assertEqual((nuevo["inicio"], nuevo["fin"], nuevo["emision"], nuevo["duracion_h"], nuevo["nivel"],
                          nuevo["sentido"], nuevo["fin_dia"]),
                         (datetime(2026, 12, 21, 6, tzinfo=HORA_PERU), None, None, None, 3, "crecida", date(2026, 12, 21)))
        self.assertEqual(nuevo["url"], "https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/avisos-hidrologicos/"
                                       "71176?stationCode=231101")
        # el extendido: su fin guardado ya pasó y la capa lo sigue listando: queda sin fin y sin emisión (la API
        # releerá el detalle), sin perder el valor ni el inicio; su fin_dia no retrocede
        self.assertEqual((extendido["fin"], extendido["emision"], extendido["duracion_h"], extendido["fin_dia"],
                          extendido["valor"], extendido["inicio"], extendido["vigente"]),
                         (None, None, None, date(2026, 12, 21), 128.16, GUARDADOS[71148]["inicio"], True))
        self.assertFalse(terminado["vigente"])            # salió de la capa: se apaga
        alertas = {a["referencia"]: a for a in conn.alertas}
        self.assertEqual(sorted(alertas), ["SENAMHI hidro N.º 1924", "SENAMHI hidro N.º 1947"])
        a = alertas["SENAMHI hidro N.º 1947"]
        self.assertEqual((a["zona"], a["nivel"], a["hasta"], a["desde"], a["valor"], a["lat"], a["lon"]),
                         ("Huánuco", "alerta", None, None, None, -9.384, -74.968))
        self.assertEqual(a["detalle"], "SENAMHI emitió un aviso hidrológico naranja por crecida del río Pachitea "
                                       "(estación Puerto Inca).")
        b = alertas["SENAMHI hidro N.º 1924"]
        self.assertEqual((b["zona"], b["nivel"], b["hasta"], b["valor"], b["umbral"]),
                         ("Loreto", "aviso", None, 128.16, 129.22))

    def test_vigente_con_fin_por_venir_que_la_capa_no_trae_no_se_apaga(self):
        # Un rojo del Napo guardado con la API (ROJO_1950) rige hasta el 23-12 a las 18:00 y la capa de las 14:10
        # del 21 no lo trae (puede venir incompleta): no se apaga ningún aviso y su alerta sigue hasta su fin. Si
        # se apagara, el río pasaría a calma sin que nada lo diga. No es falla: lo que hay salió de la capa.
        guardados = {**GUARDADOS, 71170: ROJO_1950}
        conn = _Conexion(vigiladas=[MASHCON, REQUENA], avisos=guardados, red=RED, alertas=[ALERTA_1950])
        conn, resumen = self.respaldo(conn)
        self.assertIsNone(self.excepcion)
        self.assertEqual((resumen["via"], resumen["fallas"], resumen["alertas"]), ("geoserver", [], 2))
        self.assertTrue(conn.avisos[71170]["vigente"])
        self.assertNotIn(tarea.SQL_NO_VIGENTES, conn.sentencias())
        self.assertEqual(sorted(a["referencia"] for a in conn.alertas),
                         ["SENAMHI hidro N.º 1924", "SENAMHI hidro N.º 1947", "SENAMHI hidro N.º 1950"])
        self.assertIn("respaldo: la capa no trae 1 avisos que según la API siguen vigentes (N.º 1950 hasta el 23-12 "
                      "18:00): no se apagó ningún aviso y sus alertas siguen hasta su fin", resumen["avisos"])
        # con su fin ya pasado, la capa vuelve a mandar: se apaga
        conn.avisos[71170]["fin"] = AHORA_CAPA - timedelta(minutes=5)
        conn, resumen = self.respaldo(conn)
        self.assertFalse(conn.avisos[71170]["vigente"])
        self.assertNotIn("SENAMHI hidro N.º 1950", [a["referencia"] for a in conn.alertas])

    def test_la_api_vuelve_y_completa(self):
        conn, _ = self.respaldo()
        self.assertIsNone(conn.avisos[71176]["emision"])
        # la corrida siguiente con la API: el 71176 no tiene detalle (emision null), así que se pide y completa la fila
        vigente = _vigente(71176, ce=PACHITEA, numero=1947, ini="21/12/2026 06:00", fin="22/12/2026 02:00", nivel=3,
                           titulo="SITUACIÓN ACTUAL DEL NIVEL DEL RÍO PACHITEA - ESTACIÓN PUERTO INCA")
        detalle = _detalle(71176, numero=1947, nivel=3, base=D_PACHITEA,
                           startDate="lunes, 21 de diciembre de 2026 a las 06:00 horas",
                           fin="martes, 22 de diciembre de 2026 a las 02:00 horas")
        conn, resumen = self.correr(conn, web=_web([vigente], ahora=AHORA_CAPA), ahora=AHORA_CAPA,
                                    detalles={_url(71176, PACHITEA): detalle})
        self.assertIsNone(self.excepcion)
        self.assertEqual((resumen["via"], resumen["detalles"], resumen["fallas"]), ("api", [71176], []))
        a = conn.avisos[71176]
        self.assertEqual((a["fin"], a["valor"], a["duracion_h"]),
                         (datetime(2026, 12, 22, 2, tzinfo=HORA_PERU), 7.44, 20))
        self.assertIsNotNone(a["emision"])
        self.assertFalse(conn.avisos[71148]["vigente"])   # la API ya no lo lista entre los vigentes

    def test_capa_vacia_es_falla(self):
        vacia = json.dumps({"type": "FeatureCollection", "totalFeatures": 0, "features": []}).encode()
        conn, resumen = self.respaldo(capas={sh.CAPA_URL: vacia})
        self.assertIsInstance(self.excepcion, OSError)
        self.assertNotIn(tarea.SQL_CANDADO, conn.sentencias())
        self.assertEqual((resumen["fallas"], resumen["via"]), (["lista"], None))
        self.assertIn("vino vacía: sin la API no se puede saber si de verdad no hay ningún aviso vigente",
                      resumen["avisos"][1])
        self.assertTrue(conn.avisos[71148]["vigente"])     # nada se apaga

    def test_base_de_senamhi_vieja_es_falla(self):
        conn, resumen = self.respaldo(ahora=AHORA_CAPA + timedelta(hours=5))
        self.assertIsInstance(self.excepcion, OSError)
        self.assertEqual(resumen["fallas"], ["lista"])
        self.assertIn("CapaVieja", resumen["avisos"][1])
        self.assertNotIn(tarea.SQL_CANDADO, conn.sentencias())

    def test_sin_poder_comprobar_la_base_no_se_apaga_nada(self):
        conn, resumen = self.respaldo(capas={URL_RED: OSError("timed out")})
        self.assertIsNone(self.excepcion)
        self.assertEqual((resumen["via"], resumen["fallas"], resumen["alertas"]), ("geoserver", [], 2))
        self.assertNotIn(tarea.SQL_NO_VIGENTES, conn.sentencias())
        self.assertIn(tarea.SQL_BORRAR_ALERTAS_DE, conn.sentencias())   # solo las alertas de los que lista
        self.assertTrue(conn.avisos[71162]["vigente"])
        self.assertIn("no se apagó ningún aviso", resumen["avisos"][1])

    def test_estacion_que_no_cuadra_no_se_guarda(self):
        red = {**RED, "231101": ("Pachitea", -9.5, -74.968)}   # a 12 km del punto del aviso
        conn, resumen = self.respaldo(_Conexion(avisos=GUARDADOS, red=red))
        self.assertIsNone(self.excepcion)
        self.assertEqual(resumen["fallas"], ["vigentes_ilegibles"])
        self.assertNotIn(71176, conn.avisos)
        self.assertNotIn(tarea.SQL_NO_VIGENTES, conn.sentencias())
        self.assertIn("id 71176 (N.º 1947): la estación 231101 del aviso está a 12.9 km de la guardada", resumen["avisos"][2])

    def test_aviso_ilegible_en_la_capa(self):
        fc = json.loads(CAPA_AVISOS)
        fc["features"][0]["properties"]["color_text"] = "ROJO"   # nivel 2 (naranja) con color rojo
        conn, resumen = self.respaldo(capas={sh.CAPA_URL: json.dumps(fc).encode()})
        self.assertEqual((resumen["fallas"], resumen["filas"]), (["vigentes_ilegibles"], 1))
        self.assertIn("id 71176: el nivel 2 y el color 'ROJO' no coinciden", resumen["avisos"][-1])
        self.assertNotIn(tarea.SQL_NO_VIGENTES, conn.sentencias())

    def test_sin_red_guardada_igual_se_usa(self):
        conn, resumen = self.respaldo(_Conexion(avisos=GUARDADOS, red=None))
        self.assertEqual((resumen["via"], resumen["fallas"]), ("geoserver", []))
        self.assertIn("no hay red hidrométrica guardada", resumen["avisos"][2])
        self.assertEqual(conn.sentencias()[len(PREVIAS):len(PREVIAS) + 2], [tarea.SQL_HAY_RED, tarea.SQL_CANDADO])

    def test_lista_rara_tambien_usa_el_respaldo(self):
        web = {**_web([_vigente(1)], relleno=tarea.MIN_FILAS - 10, ahora=AHORA_CAPA), **CAPAS}
        conn, resumen = self.correr(_Conexion(red=RED), web=web, ahora=AHORA_CAPA)
        self.assertIsNone(self.excepcion)
        self.assertEqual((resumen["via"], resumen["filas"], resumen["fallas"]), ("geoserver", 2, []))
        self.assertTrue(resumen["avisos"][0].startswith(f"lista: la lista de 12 meses trae {tarea.MIN_FILAS - 9} avisos"))
        self.assertNotIn(1, conn.avisos)

    def test_sin_tiempo_no_se_intenta(self):
        # cada pedido tarda 40 s: la lista cae a los 120 s, pasado PLAZO_RESPALDO_S
        conn, resumen = self.respaldo(segundos=40)
        self.assertIsInstance(self.excepcion, OSError)
        self.assertNotIn(sh.CAPA_URL, self.web.pedidos)
        self.assertEqual(resumen["avisos"][1], "respaldo: no se intentó: la tarea ya lleva 120 s (máximo 110 s)")

    def test_detalles_se_cortan_con_el_servidor_caido(self):
        caido = _http.ServidorCaido("servicios.senamhi.gob.pe no responde")
        conn, resumen = self.correr(detalles={_url(71162, PACHITEA): caido, _url(71148, REQUENA): caido})
        self.assertEqual(self.web.pedidos, _lista_urls() + [_url(71162, PACHITEA)])
        self.assertEqual(resumen["fallas"], ["detalle:71162"])

    def test_el_respaldo_cabe_en_el_limite(self):
        # lo peor: la lista cae justo en PLAZO_RESPALDO_S y las dos capas se cuelgan en cada intento (CONECTAR_S
        # para conectar y TIMEOUT para leer; la de avisos con INTENTOS_CAPA y la espera de 2 s, la de estaciones
        # con uno): las descargas terminan antes del soft de 'rios' (240 s, backend/tareas.py) y la escritura,
        # antes del duro (300 s). Si el soft llega bajando la capa de estaciones, cuenta como no comprobada (no
        # se apaga ningún aviso) y se escribe igual; si llega bajando la de avisos, queda la falla 'lista'.
        intento = _http.CONECTAR_S + _http.TIMEOUT
        peor = tarea.PLAZO_RESPALDO_S + sh.INTENTOS_CAPA * intento + 2 + intento
        self.assertLessEqual(peor, 240, peor)


class TestSql(unittest.TestCase):
    @unittest.skipUnless(sqlite3.sqlite_version_info >= (3, 39), "sqlite sin IS DISTINCT FROM")
    def test_sql_del_respaldo_en_sqlite(self):
        # SQL_AVISO_CAPA tal cual (con now() y greatest() de prueba): conserva lo de la API mientras su fin no pase,
        # deja sin fin al que SENAMHI extendió, no pisa inicio ni leyenda y crea los nuevos sin fin.
        conn = sqlite3.connect(":memory:")
        self.addCleanup(conn.close)
        conn.create_function("now", 0, lambda: "2026-12-21 14:10")
        conn.create_function("greatest", 2, max)
        conn.execute("create table aviso_hidrologico (ca integer primary key, ce text, numero int, titulo text, nivel int, "
                     "sentido text, inicio_dia text, fin_dia text, duracion_h int, vigente int, url text, visto_en text, "
                     "inicio text, fin text, emision text, valor real, significado_rojo text, ts_captura text)")
        guardar = ("insert into aviso_hidrologico (ca, ce, numero, titulo, nivel, sentido, inicio_dia, fin_dia, duracion_h, "
                   "vigente, url, visto_en, inicio, fin, emision, valor, significado_rojo) "
                   "values (?, 'X', 1, 'T', ?, 'crecida', '2026-12-14', ?, 155, 1, 'u', 'antes', '2026-12-14 06:00', ?, "
                   "'2026-12-14 07:10', 128.16, 'rojo de la API')")
        conn.execute(guardar, (1, 2, "2026-12-23", "2026-12-23 12:00"))   # fin futuro
        conn.execute(guardar, (2, 2, "2026-12-20", "2026-12-20 17:00"))   # fin vencido: extendido
        conn.execute(guardar, (3, 2, "2026-12-23", "2026-12-23 12:00"))   # fin futuro, cambia de nivel
        sql = re.sub(r"%\((\w+)\)s", r":\1", tarea.SQL_AVISO_CAPA)
        base = dict(ce="X", numero=9, titulo="OTRO", sentido="indeterminado", inicio_dia="2026-12-21",
                    fin_dia="2026-12-21", duracion_h=None, vigente=True, url="v", inicio="2026-12-21 06:00",
                    significado_rojo="rojo de la capa")
        for ca, nivel in ((1, 2), (2, 2), (3, 3), (4, 4)):
            conn.execute(sql, {**base, "ca": ca, "nivel": nivel})
        filas = {f[0]: f[1:] for f in conn.execute(
            "select ca, nivel, fin_dia, fin, duracion_h, emision, inicio, significado_rojo, numero, valor, visto_en "
            "from aviso_hidrologico")}
        self.assertEqual(filas[1], (2, "2026-12-23", "2026-12-23 12:00", 155, "2026-12-14 07:10", "2026-12-14 06:00",
                                    "rojo de la API", 1, 128.16, "2026-12-21 14:10"))
        self.assertEqual(filas[2], (2, "2026-12-21", None, None, None, "2026-12-14 06:00", "rojo de la API", 1, 128.16,
                                    "2026-12-21 14:10"))
        self.assertEqual(filas[3][:5], (3, "2026-12-23", "2026-12-23 12:00", 155, None))   # releer el detalle
        self.assertEqual(filas[4], (4, "2026-12-21", None, None, None, "2026-12-21 06:00", "rojo de la capa", 9, None,
                                    "2026-12-21 14:10"))

    def test_upsert_no_pisa_el_detalle(self):
        sql = " ".join(tarea.SQL_AVISO.split())
        self.assertIn("on conflict (ca) do update set", sql)
        self.assertIn("visto_en = now()", sql)
        actualiza = sql.split("do update set", 1)[1]
        for col in ("emision", "inicio =", "fin =", "valor", "unidad", "umbral_rojo", "areas", "significado_rojo"):
            self.assertNotIn(col, actualiza)

    def test_candado_y_vigentes(self):
        self.assertEqual(tarea.SQL_CANDADO, "select pg_advisory_xact_lock(hashtext('rios'))")
        self.assertIn("not (ca = any(%s::int[]))", tarea.SQL_NO_VIGENTES)
        self.assertEqual(tarea.SQL_PURGA, "delete from aviso_hidrologico where fin_dia < %s")

    def test_hay_tabla_mira_las_dos(self):
        self.assertIn("to_regclass('public.aviso_hidrologico') is not null", tarea.SQL_HAY_TABLA)
        self.assertIn("to_regclass('public.rio_vigilado') is not null", tarea.SQL_HAY_TABLA)

    def test_nivel_sin_pisar(self):
        aviso = " ".join(tarea.SQL_AVISO.split())
        self.assertIn("nivel = coalesce(excluded.nivel, aviso_hidrologico.nivel)", aviso)
        detalle = " ".join(tarea.SQL_DETALLE.split())
        self.assertIn("nivel = coalesce(nivel, %(nivel)s)", detalle)
        self.assertIn("(fin at time zone 'America/Lima')::date, nivel, sentido", tarea.SQL_CON_DETALLE)

    def test_sentido_sin_pisar(self):
        # la lista no devuelve a 'indeterminado' un sentido que fijó el detalle; el detalle solo lo escribe si lo sabe
        aviso = " ".join(tarea.SQL_AVISO.split())
        self.assertIn("sentido = case when excluded.sentido = 'indeterminado' then aviso_hidrologico.sentido "
                      "else excluded.sentido end", aviso)
        detalle = " ".join(tarea.SQL_DETALLE.split())
        self.assertIn("sentido = coalesce(%(sentido)s, sentido)", detalle)

    def test_alerta_hidro(self):
        self.assertEqual(tarea.SQL_BORRAR_ALERTAS, "delete from alerta where tipo = 'aviso_hidro'")
        # se vuelve a leer lo que quedó en la BD (el sentido del trigger) de los vigentes de la corrida
        self.assertIn("select ca, nivel, sentido, fin, valor, unidad, umbral_rojo, areas, significado_rojo "
                      "from aviso_hidrologico where ca = any(%s::int[])", tarea.SQL_EN_CURSO)
        sql = " ".join(tarea.SQL_ALERTA_HIDRO.split())
        self.assertIn("insert into alerta (tipo, referencia, zona, nivel, detalle, valor, umbral, geom, desde, hasta, "
                      "cobertura, en_capital) select 'aviso_hidro',", sql)
        self.assertIn("%(desde)s, %(hasta)s, null,", sql)                     # cobertura: solo de los avisos de área
        # en_capital: 25 km de la ciudad, o 100 km y el río trazado de la estación a 10 km de la ciudad; null sin punto
        self.assertIn("case when p.geom is null then null else st_dwithin(p.geom::geography, c.g, 25000) or "
                      "(st_dwithin(p.geom::geography, c.g, 100000) and exists (select 1 from rio_cauce r where "
                      "r.estaciones_senamhi && %(estaciones)s::text[] and st_dwithin(r.geom::geography, c.g, 10000))) "
                      "end", sql)
        # el punto: el de la lista o, si no vino, el de la estación en la tabla estacion
        self.assertIn("coalesce(st_setsrid(st_makepoint(%(lon)s::float8, %(lat)s::float8), 4326), (select e.geom from "
                      "estacion e where e.cod = any(%(estaciones)s::text[])", sql)
        self.assertIn("st_makepoint(%(ciudad_lon)s::float8, %(ciudad_lat)s::float8), 4326)::geography as g", sql)
        sin = " ".join(tarea.SQL_ALERTA_HIDRO_SIN_CAUCES.split())
        self.assertNotIn("rio_cauce", sin)
        self.assertIn("or (st_dwithin(p.geom::geography, c.g, 100000) and false) end", sin)
        self.assertEqual((tarea.RADIO_CIUDAD_M, tarea.RADIO_CUENCA_M, tarea.RADIO_CAUCE_M), (25000, 100000, 10000))


if __name__ == "__main__":
    unittest.main()
