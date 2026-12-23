"""
Ingesta horaria: horas, departamentos, alertas y la regla de no borrar lo que no se re-evaluó (ni
nada de ANA si no respondió), el candado, el latido de todas las tareas, el punto y en_capital de
las alertas de ríos, que la ingesta no consulte a ANA mientras el relevo de ANA esté fresco, y qué
páginas del inventario de SENAMHI se piden según lo guardado y qué pasa si no responden.
"""
import http.client
import io
import json
import logging
import re
import unittest
import urllib.error
from contextlib import contextmanager
from datetime import datetime, timedelta, timezone
from unittest import mock

from backend import alerts, config, ingesta
from backend.connectors import _http, ana, igp, noaa, senamhi
from backend.ingesta import departamentos, relevo_ana
from backend.ingesta import guardar as guardar_mod
from backend.ingesta import recolectar as recolectar_mod
from backend.ingesta.departamentos import (CIUDAD_REFERENCIA, DEPARTAMENTOS, clave, km_a_la_ciudad,
                                           nombre_departamento)
from backend.ingesta.guardar import (SQL_ALERTA, SQL_ALERTA_RIO, SQL_BORRAR_ALERTAS, SQL_CANDADO, SQL_CAUDAL,
                                     SQL_CAUDAL_SIN_ORIGEN, SQL_ESTACION, SQL_FECHA_ULTIMA_LECTURA,
                                     SQL_FECHA_ULTIMA_LECTURA_SIN_ORIGEN, SQL_HAY_CAUCES, SQL_HAY_ICEN_SERIE,
                                     SQL_HAY_ORIGEN, SQL_ICEN, SQL_ICEN_SERIE, SQL_LATIDO, SQL_LLUVIA,
                                     SQL_RIO_POR_LA_CIUDAD, guardar)
from backend.ingesta.recolectar import MIN_ESTACIONES_ANA, Pasada, filas_lluvia, recolectar


def _estacion(cod, estado="AUTOMATICA", tipo="M"):
    return senamhi.Estacion(cod=cod, nombre=f"Est {cod}", lat=-7.1, lon=-78.5,
                            tipo=tipo, categoria="EMA", estado=estado)


def _serie(cod, precip, temp=None):
    ts = [f"2026/09/22 - {h:02d}" for h in range(len(precip))]
    return senamhi.SerieHoraria(estacion=f"Est {cod}", codigo=cod, timestamps=ts,
                                precip_mm=precip, temp_c=temp if temp is not None else [])


def _caudal(estacion, departamento, valor, alerta=10.0, emergencia=20.0, lat=-7.0, lon=-78.0, rio="Rio"):
    return ana.EstacionCaudal(estacion=estacion, rio=rio, departamento=departamento, provincia="P",
                              distrito="D", operador="O", valor=valor, unidad="m3/s",
                              umbral_alerta=alerta, umbral_emergencia=emergencia,
                              tendencia="Estable", hora="13:00", lat=lat, lon=lon)


def _normales(n=MIN_ESTACIONES_ANA):
    """El resto de un reporte completo de ANA: n estaciones con dato y sin alerta ('Normal NN')."""
    return [_caudal(f"Normal {i:02d}", "Lima", 1.0) for i in range(n)]


def _fila(cod, dp, estado="AUTOMATICA", tipo="M"):
    """Una fila de recolectar.SQL_GUARDADAS: (cod, nombre, tipo, categoria, estado, departamento, lat, lon)."""
    return (cod, f"Est {cod}", tipo, "EMA", estado, DEPARTAMENTOS[dp], -7.1, -78.5)


class _BdGuardadas:
    """La BD de recolectar.guardadas(): responde `filas` (vacía por defecto) o, con `error`, no se conecta."""

    def __init__(self, filas=(), error=None):
        self.filas, self.error, self.sql = list(filas), error, []

    @contextmanager
    def conectar(self):
        if self.error is not None:
            raise self.error
        yield self

    def cursor(self):
        return self

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False

    def execute(self, sql, params=None):
        self.sql.append(sql)

    def fetchall(self):
        return list(self.filas)


class TestHoras(unittest.TestCase):
    def test_hora_de_senamhi_es_hora_de_peru(self):
        # 13:00 en Lima son las 18:00 UTC (antes se guardaba como 13:00 UTC: 5 h antes)
        self.assertEqual(senamhi.parse_ts("2026/09/22 - 13").astimezone(timezone.utc),
                         datetime(2026, 9, 22, 18, tzinfo=timezone.utc))

    def test_hora_ilegible(self):
        for malo in ("", "2026/09/22", "2026/09/22 - 24", "22/09/2026 - 13", "a - b - c"):
            self.assertIsNone(senamhi.parse_ts(malo), malo)

    def test_formato_sin_anio_de_noviembre_2026(self):
        # desde ~19-11-2026 map_red_graf.php manda "DD/MM HH:MM" sin año
        ahora = datetime(2026, 12, 18, 19, 30, tzinfo=senamhi.HORA_PERU)
        dt = senamhi.parse_ts("18/12 19:00", ahora)
        self.assertEqual(dt.astimezone(timezone.utc), datetime(2026, 12, 19, 0, tzinfo=timezone.utc))
        self.assertEqual(senamhi.parse_ts("17/12 20:00", ahora).day, 17)

    def test_formato_sin_anio_cruza_el_anio_nuevo(self):
        # el 1 de enero la serie todavía trae horas del 31 de diciembre: son del año anterior
        ahora = datetime(2027, 1, 1, 1, 0, tzinfo=senamhi.HORA_PERU)
        self.assertEqual(senamhi.parse_ts("31/12 23:00", ahora),
                         datetime(2026, 12, 31, 23, tzinfo=senamhi.HORA_PERU))
        self.assertEqual(senamhi.parse_ts("01/01 00:00", ahora),
                         datetime(2027, 1, 1, 0, tzinfo=senamhi.HORA_PERU))

    def test_formato_sin_anio_ilegible(self):
        ahora = datetime(2026, 12, 18, 19, tzinfo=senamhi.HORA_PERU)
        for malo in ("31/02 10:00", "18/12 24:00", "18/12 19:75", "18/12", "18-12 19:00", None, 5):
            self.assertIsNone(senamhi.parse_ts(malo, ahora), malo)

    def test_clave_con_anio_y_minutos_solo_si_hacen_falta(self):
        dt = datetime(2026, 12, 18, 19, tzinfo=senamhi.HORA_PERU)
        self.assertEqual(senamhi.clave_ts(dt), "2026/12/18 - 19")
        self.assertEqual(senamhi.clave_ts(dt.replace(minute=10)), "2026/12/18 - 19:10")
        # la clave vuelve a leerse igual (la usa filas_lluvia para medido_en)
        self.assertEqual(senamhi.parse_ts(senamhi.clave_ts(dt.replace(minute=10))), dt.replace(minute=10))

    def test_normalizar_serie_de_diez_minutos(self):
        # estación con casillas cada 10 min: solo la hora en punto trae valor
        ahora = datetime(2026, 12, 18, 19, 30, tzinfo=senamhi.HORA_PERU)
        cats = ["18/12 18:00", "18/12 18:10", "18/12 18:20", "18/12 19:00", "18/12 19:10", "basura"]
        precip = [0.0, None, None, 1.2, None, 3.0]
        temp = [21.1, None, None, None, None, None]
        ts, p, t, raros = senamhi.normalizar_serie(cats, precip, temp, ahora)
        self.assertEqual(ts, ["2026/12/18 - 18", "2026/12/18 - 19"])
        self.assertEqual(p, [0.0, 1.2])
        self.assertEqual(t, [21.1, None])
        self.assertEqual(raros, 1)

    def test_normalizar_serie_guarda_un_dato_fuera_de_la_hora_en_punto(self):
        ahora = datetime(2026, 12, 18, 19, 30, tzinfo=senamhi.HORA_PERU)
        ts, p, _, _ = senamhi.normalizar_serie(["18/12 18:00", "18/12 18:10", "18/12 18:00"],
                                               [0.0, 0.4, 0.2], [], ahora)
        # la hora repetida vale la última; el dato de las 18:10 se guarda con sus minutos
        self.assertEqual(ts, ["2026/12/18 - 18", "2026/12/18 - 18:10"])
        self.assertEqual(p, [0.2, 0.4])

    def test_normalizar_serie_formato_viejo_igual_que_antes(self):
        ts, p, _, raros = senamhi.normalizar_serie(["2026/09/22 - 13", "2026/09/22 - 14"], [1.0, 2.0], [])
        self.assertEqual(ts, ["2026/09/22 - 13", "2026/09/22 - 14"])
        self.assertEqual((p, raros), ([1.0, 2.0], 0))

    def test_filas_sin_hora_no_se_guardan(self):
        serie = senamhi.SerieHoraria(estacion="E", codigo="X", timestamps=["2026/09/22 - 13", "18-12"],
                                     precip_mm=[1.0, 2.0], temp_c=[])
        filas = filas_lluvia("X", serie)
        self.assertEqual([f[1] for f in filas], ["2026/09/22 - 13"])

    def test_filas_sin_temperatura_no_se_pierden(self):
        filas = filas_lluvia("X", _serie("X", [0.0, 1.5, None]))
        self.assertEqual(len(filas), 3)
        self.assertEqual([f[3] for f in filas], [0.0, 1.5, None])
        self.assertTrue(all(f[4] is None for f in filas))
        self.assertIsNotNone(filas[0][2].tzinfo)


class TestDepartamentos(unittest.TestCase):
    def test_nombres_de_distintas_fuentes_coinciden(self):
        casos = {"APURIMAC": "Apurímac", "Áncash": "Áncash", "Madre De Dios": "Madre de Dios",
                 "san martin": "San Martín", "LA LIBERTAD": "La Libertad", "Callao": "Callao",
                 "Huanuco": "Huánuco", "Junin": "Junín"}
        for entrada, esperado in casos.items():
            self.assertEqual(nombre_departamento(entrada), esperado, entrada)

    def test_vacio_y_desconocido(self):
        self.assertIsNone(nombre_departamento(""))
        self.assertIsNone(nombre_departamento("  "))
        self.assertIsNone(nombre_departamento(None))
        # un nombre que no es de ningún departamento queda sin departamento (antes 'Otra Region',
        # una zona que no existe en el selector), con un aviso en el log una sola vez por nombre
        with mock.patch.object(departamentos, "_DESCONOCIDOS", set()), \
             self.assertLogs(departamentos.log, "WARNING") as registro:
            self.assertIsNone(nombre_departamento("OTRA REGION"))
            self.assertIsNone(nombre_departamento(" otra región "))
            self.assertIsNone(nombre_departamento("Región Inventada"))
        self.assertEqual(len(registro.records), 2)
        self.assertIn("'OTRA REGION'", registro.output[0])

    def test_lima_y_callao_con_otros_nombres(self):
        casos = {"LIMA METROPOLITANA": "Lima", "Lima Provincias": "Lima", "LIMA REGION": "Lima",
                 "Región Lima": "Lima", "lima": "Lima", "PROV. CONST. DEL CALLAO": "Callao",
                 "Provincia Constitucional del Callao": "Callao", "CALLAO": "Callao"}
        for entrada, esperado in casos.items():
            self.assertEqual(nombre_departamento(entrada), esperado, entrada)

    def test_cada_departamento_tiene_ciudad_de_referencia(self):
        self.assertEqual(set(CIUDAD_REFERENCIA), {*DEPARTAMENTOS.values(), "Callao"})

    def test_clave_ignora_guiones_y_tildes(self):
        self.assertEqual(clave("La Libertad"), clave("la-libertad"))
        self.assertEqual(clave("San Martín"), "sanmartin")

    def test_cada_slug_de_senamhi_tiene_su_nombre(self):
        # los slugs de SENAMHI llevan guiones; su nombre canónico tiene que resolverse igual
        for slug_dp, nombre in DEPARTAMENTOS.items():
            self.assertEqual(nombre_departamento(slug_dp), nombre, slug_dp)
        self.assertEqual(len(DEPARTAMENTOS), 24)


class TestInventarioSenamhi(unittest.TestCase):
    def test_sin_respuesta(self):
        def error_http(codigo):
            return urllib.error.HTTPError(senamhi.BASE, codigo, "x", {}, io.BytesIO(b""))

        # no dejó conectar (Railway, 21-12-2026), se colgó, cortó o devolvió un 5xx
        for e in (urllib.error.URLError(TimeoutError("timed out")), TimeoutError("timed out"),
                  _http.ServidorCaido("www.senamhi.gob.pe no responde"), ConnectionResetError(104, "reset"),
                  http.client.IncompleteRead(b"ab", 10), error_http(503)):
            self.assertTrue(senamhi.sin_respuesta(e), repr(e))
        # respondió, pero no lo que se esperaba
        for e in (error_http(403), error_http(404), RuntimeError("No se encontró el array PruebaTest"),
                  ValueError("Expecting value"), KeyError("lat")):
            self.assertFalse(senamhi.sin_respuesta(e), repr(e))

    def test_coordenada_sin_cero_inicial(self):
        # SENAMHI publica "lat": -.1172 (JSON inválido); antes tumbaba el departamento entero
        html = ('<script>var PruebaTest = [{"nom": "GUEPPI", "cate": "EMA", "lat": -.1172, '
                '"lon": -75.2503, "ico": "M", "cod": "101004", "estado": "AUTOMATICA"}];</script>')
        with mock.patch.object(senamhi._http, "get", lambda url, params=None: html):
            [e] = senamhi.inventario_estaciones("loreto")
        self.assertEqual((e.cod, e.lat, e.lon), ("101004", -0.1172, -75.2503))


class TestAlertas(unittest.TestCase):
    def test_caudal_sin_departamento_no_inventa_zona(self):
        [a] = alerts.evaluar_caudal([_caudal("C", "", 15.0)])
        self.assertIsNone(a["zona"])
        self.assertEqual(a["nivel"], "alerta")

    def test_caudal_lleva_estacion_rio_y_punto(self):
        [a] = alerts.evaluar_caudal([_caudal("Pucallpa", "Ucayali", 15.0, lat=-8.38, lon=-74.52, rio="Ucayali")])
        self.assertEqual((a["estacion"], a["rio"], a["lat"], a["lon"]), ("Pucallpa", "Ucayali", -8.38, -74.52))


class _Cursor:
    def __init__(self, conn):
        self.conn, self.registro, self.ultima, self.rowcount = conn, conn.registro, None, -1

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False

    def execute(self, sql, params=None):
        self.registro.append((sql, params))
        self.ultima = sql

    def executemany(self, sql, filas):
        filas = list(filas)
        self.registro.append((sql, filas))
        # como psycopg: filas afectadas de todo el executemany (sin `escritas`, todas)
        self.rowcount = len(filas) if self.conn.escritas is None else self.conn.escritas

    def fetchone(self):
        sql, params = self.registro[-1]
        if sql == SQL_HAY_ORIGEN:
            return (self.conn.hay_origen,)
        if sql == SQL_HAY_CAUCES:
            return (self.conn.hay_cauces,)
        if sql == SQL_RIO_POR_LA_CIUDAD:
            return ((params[0], params[1]) in self.conn.rio_por_la_ciudad,)
        assert sql == SQL_HAY_ICEN_SERIE, sql
        return (self.conn.hay_serie,)

    def fetchall(self):
        sql, _ = self.registro[-1]
        assert sql in (SQL_FECHA_ULTIMA_LECTURA, SQL_FECHA_ULTIMA_LECTURA_SIN_ORIGEN), sql
        return list(self.conn.guardadas)


class _Conexion:
    """
    Anota cada sentencia. hay_serie: si la tabla icen_serie existe (migración aplicada).
    escritas: filas que dice haber cambiado cada executemany (None: todas las enviadas).
    hay_cauces: si la tabla rio_cauce existe. rio_por_la_ciudad: (río, estación) cuyo trazo
    pasa por la ciudad de referencia (lo que respondería SQL_RIO_POR_LA_CIUDAD). guardadas: filas
    (estación, río, fecha, hora) de la última lectura de ANA directo con valor de cada estación (lo que
    respondería SQL_FECHA_ULTIMA_LECTURA). hay_origen: si lectura_caudal ya tiene la columna origen (la
    migración del relevo comunitario).
    """

    def __init__(self, hay_serie=True, escritas=None, hay_cauces=True, rio_por_la_ciudad=(), guardadas=(),
                 hay_origen=True):
        self.registro, self.hay_serie, self.escritas = [], hay_serie, escritas
        self.hay_cauces, self.rio_por_la_ciudad = hay_cauces, set(rio_por_la_ciudad)
        self.guardadas, self.hay_origen = list(guardadas), hay_origen

    def cursor(self):
        return _Cursor(self)

    def params(self, sql):
        return [p for s, p in self.registro if s == sql]


class _BaseIngesta(unittest.TestCase):
    """Fuentes y BD simuladas (sin pruebas propias: las heredan las clases de abajo)."""

    def setUp(self):
        logging.disable(logging.CRITICAL)
        self.addCleanup(logging.disable, logging.NOTSET)
        config.ajustes.cache_clear()
        self.addCleanup(config.ajustes.cache_clear)
        env = mock.patch.dict("os.environ", {"SIMPAC_LLUVIA_DEPTS": "cajamarca"})
        env.start()
        self.addCleanup(env.stop)
        # el inventario guardado: vacío (se piden los 24 departamentos, como en una BD nueva)
        self.bd = _BdGuardadas()
        bd = mock.patch.object(recolectar_mod, "conectar", lambda: self.bd.conectar())
        bd.start()
        self.addCleanup(bd.stop)

    def _recolectar(self, ana_ok=True, ana_por_fecha=None, icen=None):
        """icen: lista de PuntoICEN que devuelve el ICEN.txt (None: el IGP está caído)."""
        def inventario(dp):
            if dp == "piura":
                raise OSError("caído")
            if dp == "cajamarca":
                return [_estacion("111"), _estacion("222"), _estacion("333", estado="REAL")]
            return []

        def serie(e):
            if e.cod == "222":
                raise OSError("timeout")
            return _serie(e.cod, [3.0] * 24, [15.0] * 24)

        if ana_por_fecha is not None:   # {"ayer": [...], "hoy": [...]}; una lista None = esa fecha falla
            hoy = datetime.now(senamhi.HORA_PERU).date()

            def reporte(fecha):
                filas = ana_por_fecha["hoy" if fecha == hoy else "ayer"]
                if filas is None:
                    raise OSError("ANA caído")
                return filas
            ana_mock = mock.Mock(side_effect=reporte)
        elif ana_ok:
            ana_mock = mock.Mock(return_value=[_caudal("C1", "CAJAMARCA", 25.0)] + _normales())
        else:
            ana_mock = mock.Mock(side_effect=OSError("ANA caído"))
        igp_mock = (mock.Mock(side_effect=OSError("IGP caído")) if icen is None
                    else mock.Mock(return_value=icen))
        with mock.patch.object(senamhi, "inventario_estaciones", inventario), \
             mock.patch.object(senamhi, "datos_horarios", serie), \
             mock.patch.object(ana, "reporte_caudal", ana_mock), \
             mock.patch.object(igp, "icen", igp_mock), \
             mock.patch.object(igp, "ultimo", side_effect=AssertionError("baja el ICEN.txt otra vez")), \
             mock.patch.object(noaa, "ultimo", return_value=None):
            p = recolectar()
        self.igp_mock = igp_mock
        return p, ana_mock

    def _guardar(self, p, hay_serie=True, escritas=None, hay_cauces=True, rio_por_la_ciudad=(), guardadas=(),
                 hay_origen=True):
        conn = _Conexion(hay_serie, escritas, hay_cauces, rio_por_la_ciudad, guardadas, hay_origen)

        @contextmanager
        def falso_conectar():
            yield conn

        with mock.patch.object(guardar_mod, "conectar", falso_conectar):
            resumen = guardar(p)
        return conn, resumen


class TestRecolectarYGuardar(_BaseIngesta):
    def test_recolectar_anota_cada_falla_y_sigue(self):
        p, ana_mock = self._recolectar(ana_ok=False)
        self.assertEqual({e.cod for _, e in p.estaciones}, {"111", "222", "333"})
        self.assertIsNone(p.caudales)
        self.assertEqual(p.alertas_caudal, [])
        hoy = datetime.now(senamhi.HORA_PERU).date()
        ayer = hoy - timedelta(days=1)
        for falla in ("senamhi:inventario:piura", "senamhi:series:1/2", f"ana:{ayer}", f"ana:{hoy}", "igp"):
            self.assertIn(falla, p.fallas)
        # solo se guarda la serie de la estación que respondió
        self.assertEqual({f[0] for f in p.lluvia}, {"111"})
        # a ANA se le piden ayer y hoy, en fechas de Perú (no del reloj UTC del contenedor)
        self.assertEqual([c.args[0] for c in ana_mock.call_args_list], [ayer, hoy])

    def test_departamento_de_ana_normalizado(self):
        p, _ = self._recolectar()
        self.assertEqual(p.caudales[0][1].departamento, "Cajamarca")
        self.assertEqual(p.alertas_caudal[0]["zona"], "Cajamarca")

    def _borrados(self, conn):
        """{tipo: referencias re-evaluadas que se borran}, sin las de relleno de _normales()."""
        return {tipo: [r for r in refs if not r.startswith("Normal ")]
                for tipo, refs, horas in conn.params(SQL_BORRAR_ALERTAS)}

    def assertRiosSinTocar(self, conn, resumen):
        """Ni se borran ni se escriben alertas de ríos, ni lecturas de ANA; el latido lo dice con None."""
        for sql in (SQL_BORRAR_ALERTAS, SQL_ALERTA_RIO, SQL_ALERTA, SQL_CAUDAL, SQL_HAY_CAUCES,
                    SQL_FECHA_ULTIMA_LECTURA, SQL_HAY_ORIGEN):
            self.assertEqual(conn.params(sql), [], sql)
        self.assertEqual((resumen["caudal"], resumen["alertas"]), (None, None))

    def test_ana_caida_no_borra_sus_alertas(self):
        # ni las re-evaluadas ni las viejas de 6 h: con ANA caída no se sabe nada de los ríos
        # (la vista alerta_actual deja de mostrarlas sola 7 h después de escritas)
        p, _ = self._recolectar(ana_ok=False)
        conn, resumen = self._guardar(p)
        self.assertRiosSinTocar(conn, resumen)

    def test_ana_casi_vacia_en_todas_las_fechas_es_falla_y_no_toca_nada(self):
        # respondió, pero sin el reporte completo en ninguna fecha: no es "todos los ríos normales"
        hoy = datetime.now(senamhi.HORA_PERU).date()
        ayer = hoy - timedelta(days=1)
        # 49 estaciones con dato (y una sin dato, que no cuenta)
        casi = [_caudal("C1", "Loreto", 25.0)] + _normales(MIN_ESTACIONES_ANA - 2) + [_caudal("C2", "Loreto", None)]
        p, _ = self._recolectar(ana_por_fecha={"ayer": casi, "hoy": []})
        self.assertIsNone(p.caudales)
        self.assertEqual((p.alertas_caudal, p.caudal_ok), ([], []))
        self.assertEqual([f for f in p.fallas if f.startswith("ana:")], [f"ana:{ayer}:vacio", f"ana:{hoy}:vacio"])
        conn, resumen = self._guardar(p)
        self.assertRiosSinTocar(conn, resumen)
        # una sola estación más con dato y el reporte ya cuenta como completo
        casi.append(_caudal("C3", "Loreto", 1.0))
        p, _ = self._recolectar(ana_por_fecha={"ayer": casi, "hoy": []})
        self.assertEqual(len(p.caudales), MIN_ESTACIONES_ANA + 1)
        self.assertEqual([f for f in p.fallas if f.startswith("ana:")], [])

    def test_ana_caida_y_vacia_anota_las_dos(self):
        hoy = datetime.now(senamhi.HORA_PERU).date()
        ayer = hoy - timedelta(days=1)
        p, _ = self._recolectar(ana_por_fecha={"ayer": None, "hoy": [_caudal("C1", "Loreto", 25.0)]})
        self.assertIsNone(p.caudales)
        self.assertEqual([f for f in p.fallas if f.startswith("ana:")], [f"ana:{ayer}", f"ana:{hoy}:vacio"])
        conn, resumen = self._guardar(p)
        self.assertRiosSinTocar(conn, resumen)

    def test_ana_ok_reemplaza_sus_alertas(self):
        p, _ = self._recolectar()
        conn, resumen = self._guardar(p)
        # las dos familias se limpian para las estaciones re-evaluadas: una estación puede
        # pasar de crecida a nivel bajo (o salir de la vaciante) sin dejar alertas viejas
        self.assertEqual(self._borrados(conn)["caudal"], ["C1 (Rio)"])
        self.assertEqual(self._borrados(conn)["nivel_bajo"], ["C1 (Rio)"])
        self.assertEqual([h for _, _, h in conn.params(SQL_BORRAR_ALERTAS)], [6, 6])
        self.assertEqual(resumen["caudal"], 1 + MIN_ESTACIONES_ANA)
        self.assertEqual([f for f in p.fallas if f.startswith("ana:")], [])

    def test_estacion_que_sale_de_la_vaciante_no_deja_alerta(self):
        # ayer muy baja (alerta por nivel bajo), hoy por encima del umbral: se borra y no se repone
        bajo = _caudal("Nanay", "Loreto", 123.0, alerta=123.09, emergencia=122.06)
        repuesto = _caudal("Nanay", "Loreto", 123.26, alerta=123.09, emergencia=122.06)
        p, _ = self._recolectar(ana_por_fecha={"ayer": [bajo], "hoy": [repuesto] + _normales()})
        self.assertEqual(p.alertas_caudal, [])
        conn, _ = self._guardar(p)
        self.assertEqual(self._borrados(conn)["nivel_bajo"], ["Nanay (Rio)"])

    def test_de_madrugada_el_reporte_de_ayer_sostiene_la_alerta(self):
        # a las 00:30 el reporte de hoy viene vacío: la emergencia de ayer no se borra
        # como si todo estuviera normal, se re-evalúa con la lectura de ayer
        ayer = datetime.now(senamhi.HORA_PERU).date() - timedelta(days=1)
        p, _ = self._recolectar(ana_por_fecha={"ayer": [_caudal("C1", "Loreto", 25.0)] + _normales(), "hoy": []})
        self.assertEqual([a["nivel"] for a in p.alertas_caudal], ["emergencia"])
        # el de hoy casi vacío es lo normal de madrugada: no es falla si el de ayer vino completo
        self.assertEqual([f for f in p.fallas if f.startswith("ana:")], [])
        # lo último guardado de C1 es de ayer, como lo que trae la pasada: se re-evalúa y se repone
        conn, resumen = self._guardar(p, guardadas=[("C1", "Rio", ayer, "13:00")])
        self.assertEqual(self._borrados(conn)["caudal"], ["C1 (Rio)"])
        self.assertEqual([f[1] for f in conn.params(SQL_ALERTA_RIO)[0]], ["C1 (Rio)"])
        self.assertEqual(resumen["avisos"], [])
        [filas] = conn.params(SQL_CAUDAL)
        self.assertEqual(filas[0][4], ayer)

    def test_hoy_caido_con_ayer_completo_no_toca_nada(self):
        # el pedido de hoy falló y el de ayer vino completo: con la lectura de ayer (normal) la alerta
        # que Pucallpa levantó hoy con la de hoy se borraría sin reemplazo y el latido diría 0 alertas
        hoy = datetime.now(senamhi.HORA_PERU).date()
        ayer = [_caudal("Pucallpa", "Ucayali", 5.0, rio="Ucayali")] + _normales()
        p, _ = self._recolectar(ana_por_fecha={"ayer": ayer, "hoy": None})
        self.assertIsNone(p.caudales)
        self.assertEqual((p.alertas_caudal, p.caudal_ok), ([], []))
        self.assertEqual([f for f in p.fallas if f.startswith("ana:")], [f"ana:{hoy}"])
        conn, resumen = self._guardar(p, guardadas=[("Pucallpa", "Ucayali", hoy, "07:00")])
        self.assertRiosSinTocar(conn, resumen)

    def test_reporte_de_hoy_sin_una_estacion_que_hoy_ya_midio(self):
        # de día el de hoy llega casi vacío (solo C3) y el de ayer completo. Pucallpa y C4 ya habían
        # medido hoy (su última lectura guardada es de hoy): con la de ayer no se borra su alerta ni se
        # escribe otra. C2 no midió hoy y se re-evalúa con la de ayer, como siempre; San Pedro del
        # Santa también (la de hoy guardada es de su homónima del Charanal)
        hoy = datetime.now(senamhi.HORA_PERU).date()
        ayer = hoy - timedelta(days=1)
        reporte_ayer = [_caudal("Pucallpa", "Ucayali", 5.0, rio="Ucayali"), _caudal("C2", "Loreto", 5.0),
                        _caudal("C4", "Loreto", 25.0), _caudal("San Pedro", "Ancash", 5.0, rio="Santa")]
        p, _ = self._recolectar(ana_por_fecha={"ayer": reporte_ayer + _normales(),
                                               "hoy": [_caudal("C3", "Loreto", 25.0)]})
        self.assertEqual([f for f in p.fallas if f.startswith("ana:")], [])
        guardadas = [("Pucallpa", "Ucayali", hoy, "07:00"), ("C2", "Rio", ayer, "13:00"), ("C3", "Rio", hoy, "13:00"),
                     ("C4", "Rio", hoy, "06:00"), ("San Pedro", "Charanal", hoy, "07:00"),
                     ("San Pedro", "Santa", ayer, "13:00")]
        conn, resumen = self._guardar(p, guardadas=guardadas)
        self.assertEqual(conn.params(SQL_FECHA_ULTIMA_LECTURA), [None])
        for tipo in ("caudal", "nivel_bajo"):
            self.assertEqual(sorted(self._borrados(conn)[tipo]), ["C2 (Rio)", "C3 (Rio)", "San Pedro (Santa)"])
        # C4 seguía en alerta con la de ayer: tampoco se escribe con esa lectura (queda la de hoy)
        [filas] = conn.params(SQL_ALERTA_RIO)
        self.assertEqual([f[1] for f in filas], ["C3 (Rio)"])
        self.assertEqual(resumen["alertas"], 1)
        self.assertEqual(resumen["avisos"], ["ana: 2 estaciones ya tenían una lectura más nueva que la de este "
                                             "reporte: sus alertas no se tocaron"])
        # las lecturas de ayer se guardan igual (son las mismas que ya estaban)
        [filas_caudal] = conn.params(SQL_CAUDAL)
        self.assertIn(("Pucallpa", "Ucayali", ayer), [(f[0], f[1], f[4]) for f in filas_caudal])

    def test_las_atrasadas_se_miden_con_ana_directo_con_valor(self):
        # la última lectura de cada estación de ANA directo y con valor: una fila del relevo comunitario (aunque
        # tenga una hora tardía, inventada y deshecha) o una sin valor no frenan a ANA directo, que manda
        self.assertIn("from lectura_caudal where", SQL_FECHA_ULTIMA_LECTURA)
        self.assertIn("valor is not null and origen is null", SQL_FECHA_ULTIMA_LECTURA)
        self.assertIn("distinct on (estacion, rio)", SQL_FECHA_ULTIMA_LECTURA)
        # y al escribir la misma clave, la fila queda de ANA directo
        self.assertIn("origen=excluded.origen", SQL_CAUDAL)
        self.assertIn("lectura_caudal.origen) is distinct from", SQL_CAUDAL)

    def test_sin_la_columna_origen_la_ingesta_sigue_como_antes(self):
        # antes de aplicar la migración del relevo comunitario, lectura_caudal no tiene origen
        hoy = datetime.now(senamhi.HORA_PERU).date()
        p, _ = self._recolectar()
        conn, resumen = self._guardar(p, hay_origen=False, guardadas=[("C1", "Rio", hoy, "23:59")])
        self.assertEqual(conn.params(SQL_HAY_ORIGEN), [None])
        self.assertEqual((conn.params(SQL_CAUDAL), conn.params(SQL_FECHA_ULTIMA_LECTURA)), ([], []))
        [filas] = conn.params(SQL_CAUDAL_SIN_ORIGEN)
        self.assertEqual(len(filas), resumen["caudal"])
        self.assertEqual(conn.params(SQL_FECHA_ULTIMA_LECTURA_SIN_ORIGEN), [None])
        self.assertNotIn("origen", SQL_CAUDAL_SIN_ORIGEN + SQL_FECHA_ULTIMA_LECTURA_SIN_ORIGEN)
        # la de C1 de hoy guardada más nueva: no se toca, como siempre
        self.assertNotIn("C1 (Rio)", self._borrados(conn)["caudal"])

    def test_una_hora_anterior_del_mismo_dia_no_reemplaza_la_alerta(self):
        # se compara fecha y hora: con la última guardada de hoy a las 14:00 (la trajo ANA directo), una pasada
        # con la de las 13:00 de hoy (el relevo comunitario todavía no confirma la de las 14:00) no borra su
        # alerta ni escribe otra; con la misma hora, sí se re-evalúa (una corrección de ANA)
        hoy = datetime.now(senamhi.HORA_PERU).date()
        for hora, tocada in (("14:00", False), ("13:00", True), ("12:00", True)):
            with self.subTest(hora=hora):
                p, _ = self._recolectar(ana_por_fecha={"ayer": _normales(), "hoy": [_caudal("C1", "Loreto", 25.0)]})
                conn, resumen = self._guardar(p, guardadas=[("C1", "Rio", hoy, hora)])
                self.assertEqual("C1 (Rio)" in self._borrados(conn)["caudal"], tocada)
                self.assertEqual(bool(resumen["avisos"]), not tocada)

    def test_lectura_de_hoy_gana_salvo_que_venga_sin_dato(self):
        p, _ = self._recolectar(ana_por_fecha={
            "ayer": [_caudal("C1", "Loreto", 25.0), _caudal("C2", "Loreto", 25.0)] + _normales(),
            "hoy": [_caudal("C1", "Loreto", 5.0), _caudal("C2", "Loreto", None)],
        })
        valores = {c.estacion: c.valor for _, c in p.caudales if c.estacion in ("C1", "C2")}
        self.assertEqual(valores, {"C1": 5.0, "C2": 25.0})

    def test_estacion_ausente_conserva_su_alerta(self):
        # C9 no vino ni ayer ni hoy: su alerta no se toca (caduca sola a las 6 h)
        p, _ = self._recolectar(ana_por_fecha={"ayer": None, "hoy": [_caudal("C1", "Loreto", 5.0)] + _normales()})
        conn, _ = self._guardar(p)
        self.assertNotIn("C9 (Rio)", self._borrados(conn)["caudal"])
        self.assertEqual(self._borrados(conn)["caudal"], ["C1 (Rio)"])
        hoy = datetime.now(senamhi.HORA_PERU).date()
        self.assertEqual([f for f in p.fallas if f.startswith("ana:")], [f"ana:{hoy - timedelta(days=1)}"])

    def test_estaciones_se_guardan_con_su_departamento(self):
        p, _ = self._recolectar()
        conn, _ = self._guardar(p)
        [filas] = conn.params(SQL_ESTACION)
        self.assertEqual({f[5] for f in filas}, {"Cajamarca"})

    def test_pasada_vacia_no_falla(self):
        # sin ANA (caudales None) tampoco se tocan sus alertas
        conn, resumen = self._guardar(Pasada())
        self.assertEqual(resumen["estaciones"], 0)
        self.assertRiosSinTocar(conn, resumen)

    def test_ingesta_no_toca_alertas_de_lluvia(self):
        # 3 mm cada hora (72 mm en 24 h) eran una emergencia con los umbrales retirados de
        # SIFEC; ahora las de lluvia las escribe solo la tarea lluvia_nacional
        p, _ = self._recolectar()
        self.assertEqual(len(p.lluvia), 24)
        conn, resumen = self._guardar(p)
        familias = {"caudal", "nivel_bajo"}
        self.assertLessEqual(set(self._borrados(conn)), familias)
        [filas] = conn.params(SQL_ALERTA_RIO)
        self.assertLessEqual({f[0] for f in filas}, familias)
        self.assertEqual(conn.params(SQL_ALERTA), [])   # el genérico, sin punto: ya no se usa
        self.assertEqual(resumen["alertas"], 1)   # la de caudal de C1

    def test_lluvia_se_escribe_en_el_orden_de_lluvia_nacional(self):
        # las dos tareas escriben la última hora de las mismas estaciones: por (cod, ts) no se traban entre sí
        fila = lambda cod, ts: (cod, ts, None, 1.0, 20.0)
        desorden = [fila("472A", "2026/12/19 - 10"), fila("106", "2026/12/19 - 11"), fila("106", "2026/12/19 - 10")]
        conn, _ = self._guardar(Pasada(lluvia=desorden))
        [filas] = conn.params(SQL_LLUVIA)
        self.assertEqual([(f[0], f[1]) for f in filas],
                         [("106", "2026/12/19 - 10"), ("106", "2026/12/19 - 11"), ("472A", "2026/12/19 - 10")])

    def test_candado_primero_y_una_vez(self):
        # dos workers o las dos corridas del arranque: las ingestas van en serie
        self.assertEqual(SQL_CANDADO, "select pg_advisory_xact_lock(hashtext('ingesta'))")
        p, _ = self._recolectar()
        for pasada in (p, Pasada()):
            conn, _ = self._guardar(pasada)
            self.assertEqual(conn.registro[0], (SQL_CANDADO, None))
            self.assertEqual([s for s, _ in conn.registro].count(SQL_CANDADO), 1)

    def test_latido_con_el_resumen(self):
        p, _ = self._recolectar()
        conn, resumen = self._guardar(p)
        [(servicio, datos)] = conn.params(SQL_LATIDO)
        self.assertEqual(servicio, "ingesta")
        self.assertEqual(json.loads(datos), resumen)

    def test_icen_solo_se_reemplaza_por_uno_mas_nuevo(self):
        p = Pasada(icen=igp.PuntoICEN(2026, 5, 1.98))
        conn, _ = self._guardar(p)
        self.assertEqual(conn.params(SQL_ICEN), [("ICEN", "2026-05", 1.98, "Cálida moderada", "IGP")])
        self.assertIn("excluded.periodo > indice.periodo", SQL_ICEN)


AHORA_BD = datetime(2026, 12, 19, 4, 30, tzinfo=timezone.utc)   # now() de la BD
ESCRITOR = "sifec-worker@pc-lima"


class TestInventarioGuardado(_BaseIngesta):
    """El inventario de SENAMHI: qué páginas se piden según lo guardado y qué pasa si no responden."""

    CAIDO = urllib.error.URLError(TimeoutError("timed out"))
    MOTIVO = "URLError: <urlopen error timed out>"

    def guardar_todo(self, menos=()):
        """Una estación guardada en cada departamento y, en Cajamarca, además 111 y 222 (automáticas) y 333."""
        filas = [_fila(f"{dp}-1", dp, estado="REAL") for dp in DEPARTAMENTOS if dp not in menos]
        if "cajamarca" not in menos:
            filas += [_fila("111", "cajamarca"), _fila("222", "cajamarca"), _fila("333", "cajamarca", estado="REAL")]
        self.bd = _BdGuardadas(filas)

    def correr(self, paginas, turno="amazonas"):
        """
        recolectar() con el turno fijo. paginas: {departamento: estaciones o la excepción de su pedido}; las
        demás responden vacías. Devuelve (pasada, departamentos pedidos, (cod, cod_old) de cada serie pedida).
        """
        pedidos, series = [], []

        def inventario(dp):
            pedidos.append(dp)
            respuesta = paginas.get(dp, [])
            if isinstance(respuesta, Exception):
                raise respuesta
            return respuesta

        def serie(e):
            series.append((e.cod, e.cod_old))
            return _serie(e.cod, [1.0] * 3)

        with mock.patch.object(senamhi, "inventario_estaciones", inventario), \
             mock.patch.object(senamhi, "datos_horarios", serie), \
             mock.patch.object(recolectar_mod, "turno", lambda ahora=None: turno), \
             mock.patch.object(ana, "reporte_caudal", return_value=_normales()), \
             mock.patch.object(igp, "icen", side_effect=OSError("IGP caído")), \
             mock.patch.object(noaa, "ultimo", return_value=None):
            p = recolectar()
        return p, sorted(pedidos), sorted(series)

    @staticmethod
    def de_senamhi(p):
        """(fallas, avisos) de SENAMHI de la pasada."""
        return ([f for f in p.fallas if f.startswith("senamhi")], [a for a in p.avisos if a.startswith("senamhi")])

    def cajamarca(self, *mas):
        return [_estacion("111"), _estacion("222"), _estacion("333", estado="REAL"), *mas]

    def test_turno_uno_por_hora_los_24_en_un_dia(self):
        dia = [recolectar_mod.turno(datetime(2026, 12, 21, h, 30, tzinfo=senamhi.HORA_PERU)) for h in range(24)]
        self.assertEqual(sorted(dia), sorted(DEPARTAMENTOS))
        # al día siguiente, a cada uno le toca una hora antes
        manana = [recolectar_mod.turno(datetime(2026, 12, 22, h, 30, tzinfo=senamhi.HORA_PERU)) for h in range(24)]
        self.assertEqual(manana[:-1], dia[1:])
        # la hora es la de Lima, no la UTC del contenedor: las 03:30 UTC del 22 son las 22:30 del 21
        self.assertEqual(recolectar_mod.turno(datetime(2026, 12, 22, 3, 30, tzinfo=timezone.utc)), dia[22])

    def test_lo_guardado_por_departamento(self):
        self.bd = _BdGuardadas([_fila("1", "ancash"), ("2", "X", "M", "EMA", "AUTOMATICA", "Narnia", 0.0, 0.0),
                                ("3", "Y", None, None, None, "Cajamarca", None, None)])
        g = recolectar_mod.guardadas()
        self.assertEqual(self.bd.sql, [recolectar_mod.SQL_GUARDADAS])
        self.assertEqual(g.dp_de, {"1": "ancash", "3": "cajamarca"})        # Áncash se guarda con tilde
        self.assertEqual(g.de("cajamarca"), [senamhi.Estacion(cod="3", nombre="Y", lat=None, lon=None, tipo="",
                                                              categoria="", estado="")])
        self.assertEqual(g.de("piura"), [])

    def test_con_todo_guardado_se_piden_la_lluvia_y_el_turno(self):
        self.guardar_todo()
        p, pedidos, series = self.correr({"cajamarca": self.cajamarca(_estacion("444")),
                                          "amazonas": [_estacion("amazonas-1", estado="REAL")]})
        self.assertEqual(pedidos, ["amazonas", "cajamarca"])
        # las series salen de la página recién bajada: 444 es nueva
        self.assertEqual(series, [("111", ""), ("222", ""), ("444", "")])
        self.assertEqual(sorted(e.cod for _, e in p.estaciones), ["111", "222", "333", "444", "amazonas-1"])
        self.assertEqual(self.de_senamhi(p), ([], []))

    def test_departamento_sin_nada_guardado_se_pide(self):
        self.guardar_todo(menos=("piura", "tumbes"))
        _, pedidos, _ = self.correr({"cajamarca": self.cajamarca()}, turno="cajamarca")
        self.assertEqual(pedidos, ["cajamarca", "piura", "tumbes"])

    def test_senamhi_no_responde_una_sola_nota(self):
        # Desde Railway: ninguna página deja conectar. Antes eran 24 fallas y ninguna serie (sin estaciones)
        self.guardar_todo(menos=("piura",))
        caido = {dp: self.CAIDO for dp in ("amazonas", "cajamarca")}
        p, pedidos, series = self.correr({**caido, "piura": _http.ServidorCaido("no dejó conectar")})
        self.assertEqual(pedidos, ["amazonas", "cajamarca", "piura"])
        self.assertEqual(series, [])                         # fallarían igual
        self.assertEqual(p.estaciones, [])
        fallas, avisos = self.de_senamhi(p)
        # piura no tiene nada guardado con que seguir; las series de Cajamarca no se leyeron
        self.assertEqual(fallas, ["senamhi:inventario:piura", "senamhi:series:2/2"])
        self.assertEqual(avisos, [f"senamhi: www.senamhi.gob.pe no responde ({self.MOTIVO}): el inventario sigue con "
                                  "las estaciones guardadas y las series de lluvia no se piden"])

    def test_series_con_las_estaciones_guardadas(self):
        self.guardar_todo()
        p, _, series = self.correr({"cajamarca": self.CAIDO, "amazonas": [_estacion("amazonas-1", estado="REAL")]})
        self.assertEqual(series, [("111", ""), ("222", "")])  # sin cod_old: la tabla no lo tiene
        self.assertEqual({f[0] for f in p.lluvia}, {"111", "222"})
        self.assertEqual(self.de_senamhi(p), ([], [f"senamhi: no respondió el inventario de cajamarca ({self.MOTIVO}); "
                                                   "siguen sus estaciones guardadas"]))

    def test_pagina_con_otra_forma_es_falla_y_sigue_lo_guardado(self):
        self.guardar_todo()
        # con un slug que no reconoce, SENAMHI devuelve las estaciones del país entero
        del_pais = [_estacion(f"{dp}-1", estado="REAL") for dp in DEPARTAMENTOS]
        p, _, series = self.correr({"cajamarca": [], "amazonas": del_pais})
        self.assertEqual(series, [("111", ""), ("222", "")])
        self.assertEqual(p.estaciones, [])                   # ni se reasignan las de otros departamentos
        self.assertEqual(self.de_senamhi(p), (
            ["senamhi:inventario:amazonas", "senamhi:inventario:cajamarca"],
            ["senamhi inventario amazonas: trae 23 estaciones guardadas en otros departamentos y 1 del suyo; "
             "se usan sus estaciones guardadas (1)",
             "senamhi inventario cajamarca: vino vacía; se usan sus estaciones guardadas (4)"]))

    def test_respondio_con_un_error_es_falla(self):
        self.guardar_todo()
        prohibido = urllib.error.HTTPError(senamhi.BASE, 403, "Forbidden", {}, io.BytesIO(b""))
        p, _, series = self.correr({"cajamarca": prohibido,
                                    "amazonas": RuntimeError("No se encontró el array PruebaTest en el HTML")})
        self.assertEqual(series, [("111", ""), ("222", "")])  # SENAMHI respondió: las series se piden
        self.assertEqual(self.de_senamhi(p), (
            ["senamhi:inventario:amazonas", "senamhi:inventario:cajamarca"],
            ["senamhi inventario amazonas: RuntimeError: No se encontró el array PruebaTest en el HTML; "
             "se usan sus estaciones guardadas (1)",
             "senamhi inventario cajamarca: HTTPError: HTTP Error 403: Forbidden; se usan sus estaciones guardadas (4)"]))

    def test_sin_poder_leer_lo_guardado_se_piden_los_24(self):
        self.bd = _BdGuardadas(error=OSError("la BD no responde"))
        p, pedidos, series = self.correr({"cajamarca": self.cajamarca()})
        self.assertEqual(pedidos, sorted(DEPARTAMENTOS))
        self.assertEqual(series, [("111", ""), ("222", "")])
        self.assertEqual(self.de_senamhi(p), ([], ["senamhi: no se pudo leer el inventario guardado (OSError); "
                                                   "se pidieron los 24 departamentos"]))


def _latido_relevo(hace_min=30, **cambios):
    """Fila de relevo_ana.SQL_LATIDO_RELEVO (ts, resumen, now() de la BD) de un relevo que escribió hace `hace_min`."""
    resumen = {"caudal": 140, "alertas": 1, "fechas": {}, "fallas": [], "avisos": [], "escritor": ESCRITOR, **cambios}
    return AHORA_BD - timedelta(minutes=hace_min), resumen, AHORA_BD


class _ConexionRelevo:
    """La conexión corta de relevo_ana.vigente(): responde SQL_LATIDO_RELEVO con `fila` (None: no hay latido)."""

    def __init__(self, fila):
        self.fila, self.sql = fila, None

    def cursor(self):
        return self

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False

    def execute(self, sql, params=None):
        self.sql = sql

    def fetchone(self):
        assert self.sql == relevo_ana.SQL_LATIDO_RELEVO, self.sql
        return self.fila


class TestIngestaYRelevo(_BaseIngesta):
    """run(): con el relevo de ANA fresco la ingesta no consulta a ANA ni toca nada suyo; si no, como siempre."""

    def correr(self, fila=None, falla_latido=None):
        """
        run() completo. fila: lo que responde el latido del relevo (None: nunca escribió); falla_latido: la
        excepción al leerlo. Devuelve (conexión de guardar, resumen, orden): orden anota la lectura del latido del
        relevo, cada pedido a ANA y la conexión de guardar, en el orden en que pasaron.
        """
        conn = _Conexion()
        orden = []

        @contextmanager
        def conectar_relevo():
            orden.append("latido del relevo")
            if falla_latido is not None:
                raise falla_latido
            yield _ConexionRelevo(fila)

        @contextmanager
        def conectar_guardar():
            orden.append("guardar")
            yield conn

        def reporte(fecha):
            orden.append("ana")
            return [_caudal("C1", "CAJAMARCA", 25.0)] + _normales()

        with mock.patch.object(relevo_ana, "conectar", conectar_relevo), \
             mock.patch.object(guardar_mod, "conectar", conectar_guardar), \
             mock.patch.object(senamhi, "inventario_estaciones", return_value=[]), \
             mock.patch.object(ana, "reporte_caudal", side_effect=reporte), \
             mock.patch.object(igp, "icen", side_effect=OSError("IGP caído")), \
             mock.patch.object(noaa, "ultimo", return_value=None):
            resumen = ingesta.run()
        [(servicio, datos)] = conn.params(SQL_LATIDO)
        self.assertEqual((servicio, json.loads(datos)), ("ingesta", resumen))
        return conn, resumen, orden

    def test_relevo_fresco_la_ingesta_no_consulta_a_ana(self):
        conn, resumen, orden = self.correr(_latido_relevo(hace_min=30))
        # el latido del relevo se lee antes de salir a la red, en su propia conexión; a ANA no se le pide nada
        self.assertEqual(orden, ["latido del relevo", "guardar"])
        self.assertEqual(resumen["ana"], {"relevo": ESCRITOR, "ts": (AHORA_BD - timedelta(minutes=30)).isoformat()})
        self.assertEqual((resumen["caudal"], resumen["alertas"]), (None, None))
        self.assertEqual(resumen["fallas"], ["igp"])      # ninguna de ANA
        # las lecturas y las alertas de ríos son del relevo: ni se borran ni se escriben
        for sql in (SQL_CAUDAL, SQL_FECHA_ULTIMA_LECTURA, SQL_BORRAR_ALERTAS, SQL_ALERTA_RIO, SQL_HAY_CAUCES,
                    SQL_HAY_ORIGEN):
            self.assertEqual(conn.params(sql), [], sql)

    def test_relevo_comunitario_fresco_la_ingesta_igual_consulta_a_ana(self):
        # el latido 'ana' que escriben los teléfonos con la app SIFEC (relevo_comunidad.py) no frena a la ingesta:
        # lo que llega por los teléfonos lo puede mandar cualquiera, y ANA directo, si responde, es mejor
        for hace_min in (10, 30, relevo_ana.RELEVO_FRESCO_MIN + 1):
            with self.subTest(hace_min=hace_min):
                fila = _latido_relevo(hace_min=hace_min, escritor="sifec-railway", fuente="comunidad",
                                      al_dia_en=(AHORA_BD - timedelta(minutes=hace_min)).isoformat())
                _, resumen, orden = self.correr(fila)
                self.assertEqual(orden, ["latido del relevo", "ana", "ana", "guardar"])
                self.assertNotIn("ana", resumen)
                self.assertEqual((resumen["caudal"], resumen["alertas"]), (1 + MIN_ESTACIONES_ANA, 1))

    def test_relevo_fresco_hasta_90_minutos(self):
        _, resumen, orden = self.correr(_latido_relevo(hace_min=relevo_ana.RELEVO_FRESCO_MIN))
        self.assertNotIn("ana", orden)
        self.assertIn("ana", resumen)

    def test_relevo_viejo_ausente_o_fallando_la_ingesta_consulta_a_ana(self):
        casos = {"viejo": _latido_relevo(hace_min=relevo_ana.RELEVO_FRESCO_MIN + 1), "nunca escribió": None,
                 "ANA no le respondió": _latido_relevo(caudal=None, alertas=None, fallas=["ana:2026-12-18"]),
                 "escribió con una falla": _latido_relevo(fallas=["ana:2026-12-17"])}
        for nombre, fila in casos.items():
            with self.subTest(nombre):
                conn, resumen, orden = self.correr(fila)
                self.assertEqual(orden, ["latido del relevo", "ana", "ana", "guardar"])
                self.assertNotIn("ana", resumen)
                self.assertEqual((resumen["caudal"], resumen["alertas"]), (1 + MIN_ESTACIONES_ANA, 1))
                self.assertEqual(len(conn.params(SQL_CAUDAL)), 1)
                self.assertEqual([f for f in resumen["fallas"] if f.startswith("ana")], [])

    def test_sin_poder_leer_el_latido_del_relevo_se_consulta_a_ana(self):
        conn, resumen, orden = self.correr(falla_latido=OSError("la BD no responde"))
        self.assertEqual(orden, ["latido del relevo", "ana", "ana", "guardar"])
        self.assertEqual(resumen["caudal"], 1 + MIN_ESTACIONES_ANA)
        self.assertIn("ana: no se pudo leer el latido del relevo (OSError); se consultó a ANA", resumen["avisos"])


class TestLatido(unittest.TestCase):
    """
    SQL_LATIDO lo usan todas las tareas con los mismos dos parámetros (servicio, resumen). Las pruebas
    no tienen PostgreSQL: se fija su texto por partes.
    """

    def test_mismos_parametros(self):
        self.assertEqual(SQL_LATIDO.count("%s"), 2)
        self.assertIn("from (values (%s::text, %s::jsonb)) as nuevo (servicio, resumen)", SQL_LATIDO)
        self.assertIn("on conflict (servicio) do update set ts = now(), resumen = excluded.resumen || ", SQL_LATIDO)

    def test_fallas_que_no_son_una_lista_no_rompen(self):
        # jsonb_array_length da error con lo que no es una lista: cada uso va detrás de jsonb_typeof
        usos = re.findall(r"jsonb_array_length\(([\w.]+) -> 'fallas'\)", SQL_LATIDO)
        self.assertEqual(sorted(set(usos)), ["excluded.resumen", "resumen"])
        for r in usos:
            self.assertIn(f"(case when jsonb_typeof({r} -> 'fallas') = 'array' "
                          f"then jsonb_array_length({r} -> 'fallas') > 0 else false end)", SQL_LATIDO)
        self.assertEqual(SQL_LATIDO.count("jsonb_array_length("), SQL_LATIDO.count("jsonb_typeof("))

    def test_ok_en_fallando_desde_y_escritor(self):
        hay = "(case when jsonb_typeof({r} -> 'fallas') = 'array' then jsonb_array_length({r} -> 'fallas') > 0 else false end)"
        nueva, conflicto = hay.format(r="resumen"), hay.format(r="excluded.resumen")
        # primera vez: ok_en = ahora si no hay fallas; fallando_desde = ahora si las hay
        self.assertIn(f"'ok_en', case when {nueva} then null else now() end", SQL_LATIDO)
        self.assertIn(f"'fallando_desde', case when {nueva} then now() end", SQL_LATIDO)
        # después: con fallas se queda el ok_en de la fila anterior; fallando_desde se conserva
        # mientras siga fallando (JSON null de una fila vieja cuenta como "no había")
        self.assertIn(f"'ok_en', case when {conflicto} then latido.resumen -> 'ok_en' "
                      "else excluded.resumen -> 'ok_en' end", SQL_LATIDO)
        self.assertIn(f"'fallando_desde', case when {conflicto} then coalesce(nullif(latido.resumen -> "
                      "'fallando_desde', 'null'), excluded.resumen -> 'fallando_desde') end", SQL_LATIDO)
        self.assertIn("'escritor', current_setting('application_name', true)", SQL_LATIDO)
        # lo calculado va a la derecha del ||: manda sobre lo que traiga el resumen de la tarea
        self.assertEqual(SQL_LATIDO.count("resumen || jsonb_build_object("), 2)


class TestAlertasDeRiosConPunto(_BaseIngesta):
    """caudal y nivel_bajo: geom = punto de la estación y en_capital (llega a la ciudad del departamento)."""

    def _ciudad(self, depto):
        _, lat, lon = CIUDAD_REFERENCIA[depto]
        return lat, lon

    def _escritas(self, estaciones, **kwargs):
        p, _ = self._recolectar(ana_por_fecha={"ayer": estaciones + _normales(), "hoy": []})
        conn, _ = self._guardar(p, **kwargs)
        [filas] = conn.params(SQL_ALERTA_RIO)
        return conn, {f[1]: f for f in filas}

    def test_sql(self):
        self.assertEqual(SQL_ALERTA_RIO.count("%s"), 10)
        self.assertIn("(tipo,referencia,zona,nivel,detalle,valor,umbral,geom,en_capital)", SQL_ALERTA_RIO)
        self.assertIn("ST_SetSRID(ST_MakePoint(%s,%s),4326)", SQL_ALERTA_RIO)
        # el genérico (ya sin uso: avisos.py tiene el suyo) no cambia: sus siete parámetros
        self.assertEqual(SQL_ALERTA, "insert into alerta (tipo,referencia,zona,nivel,detalle,valor,umbral) "
                                     "values (%s,%s,%s,%s,%s,%s,%s)")
        self.assertIn("to_regclass('public.rio_cauce')", SQL_HAY_CAUCES)
        self.assertIn("from rio_cauce where rio = %s and %s = any (estaciones)", SQL_RIO_POR_LA_CIUDAD)
        self.assertIn("st_dwithin(geom::geography, st_setsrid(st_makepoint(%s, %s), 4326)::geography, %s)",
                      SQL_RIO_POR_LA_CIUDAD)

    def test_punto_y_en_capital_por_distancia_y_por_el_rio(self):
        lat, lon = self._ciudad("Loreto")
        estaciones = [
            _caudal("Enapu", "Loreto", 25.0, lat=lat + 0.05, lon=lon),     # ~6 km: llega
            _caudal("Rio Cerca", "Loreto", 25.0, lat=lat + 0.54, lon=lon, rio="Nanay"),   # ~60 km, su río pasa
            _caudal("Rio Lejos", "Loreto", 25.0, lat=lat + 0.54, lon=lon, rio="Napo"),    # ~60 km, su río no
            _caudal("Lejos", "Loreto", 25.0, lat=lat + 1.35, lon=lon, rio="Nanay"),       # ~150 km: no se pregunta
            _caudal("Sin Punto", "Loreto", 25.0, lat=None, lon=None),
            _caudal("Sin Depto", "", 25.0, lat=lat, lon=lon),
        ]
        self.assertLess(km_a_la_ciudad("Loreto", lat + 0.05, lon), 25)
        self.assertTrue(25 < km_a_la_ciudad("Loreto", lat + 0.54, lon) < 100)
        self.assertGreater(km_a_la_ciudad("Loreto", lat + 1.35, lon), 100)
        conn, filas = self._escritas(estaciones, rio_por_la_ciudad={("Nanay", "Rio Cerca"), ("Nanay", "Lejos")})
        en_capital = {ref: f[9] for ref, f in filas.items()}
        self.assertEqual(en_capital, {"Enapu (Rio)": True, "Rio Cerca (Nanay)": True, "Rio Lejos (Napo)": False,
                                      "Lejos (Nanay)": False, "Sin Punto (Rio)": None, "Sin Depto (Rio)": False})
        # geom: ST_MakePoint(lon, lat) de la estación; sin punto, null
        self.assertEqual(filas["Enapu (Rio)"][7:9], (lon, lat + 0.05))
        self.assertEqual(filas["Sin Punto (Rio)"][7:9], (None, None))
        self.assertEqual(filas["Enapu (Rio)"][:7], ("caudal", "Enapu (Rio)", "Loreto", "emergencia",
                                                    "Nivel 25.0 m3/s, estable", 25.0, 20.0))
        # el trazo solo se consulta entre 25 y 100 km, con el río y la estación y la ciudad (lon, lat)
        self.assertEqual(conn.params(SQL_RIO_POR_LA_CIUDAD), [("Nanay", "Rio Cerca", lon, lat, 10000.0),
                                                              ("Napo", "Rio Lejos", lon, lat, 10000.0)])
        self.assertEqual(conn.params(SQL_HAY_CAUCES), [None])   # una sola vez por pasada

    def test_sin_tabla_de_cauces(self):
        lat, lon = self._ciudad("Ucayali")
        estaciones = [_caudal("Pucallpa", "Ucayali", 25.0, lat=lat + 0.03, lon=lon, rio="Ucayali"),
                      _caudal("Aguas Arriba", "Ucayali", 25.0, lat=lat + 0.54, lon=lon, rio="Ucayali")]
        conn, filas = self._escritas(estaciones, hay_cauces=False, rio_por_la_ciudad={("Ucayali", "Aguas Arriba")})
        self.assertEqual({ref: f[9] for ref, f in filas.items()},
                         {"Pucallpa (Ucayali)": True, "Aguas Arriba (Ucayali)": False})
        self.assertEqual(conn.params(SQL_HAY_CAUCES), [None])
        self.assertEqual(conn.params(SQL_RIO_POR_LA_CIUDAD), [])

    def test_cerca_de_la_ciudad_no_consulta_la_bd(self):
        lat, lon = self._ciudad("Lima")
        conn, filas = self._escritas([_caudal("Puente Huachipa", "Lima", 25.0, lat=lat + 0.02, lon=lon + 0.14)])
        self.assertIs(filas["Puente Huachipa (Rio)"][9], True)
        self.assertEqual(conn.params(SQL_HAY_CAUCES) + conn.params(SQL_RIO_POR_LA_CIUDAD), [])

    def test_regla_en_capital(self):
        lat, lon = self._ciudad("Cajamarca")
        preguntado = []

        def rio(a):
            preguntado.append(a["estacion"])
            return True

        casos = [({"zona": "Cajamarca", "lat": lat, "lon": lon, "estacion": "A"}, True),
                 ({"zona": "Cajamarca", "lat": lat + 0.2, "lon": lon, "estacion": "B"}, True),       # ~22 km
                 ({"zona": "Cajamarca", "lat": lat + 0.5, "lon": lon, "estacion": "C"}, True),       # ~56 km: río
                 ({"zona": "Cajamarca", "lat": lat + 0.95, "lon": lon, "estacion": "D"}, False),     # ~106 km
                 ({"zona": None, "lat": lat, "lon": lon, "estacion": "E"}, False),
                 ({"zona": "Narnia", "lat": lat, "lon": lon, "estacion": "F"}, False),
                 ({"zona": "Cajamarca", "lat": None, "lon": lon, "estacion": "G"}, None)]
        for a, esperado in casos:
            self.assertIs(guardar_mod.en_capital(a, rio), esperado, a)
        self.assertEqual(preguntado, ["C"])


def _meses(desde_anio, desde_mes, n, valor=0.1):
    """n PuntoICEN mensuales consecutivos desde (desde_anio, desde_mes)."""
    k0 = desde_anio * 12 + desde_mes - 1
    return [igp.PuntoICEN((k0 + i) // 12, (k0 + i) % 12 + 1, round(valor + i / 100, 2)) for i in range(n)]


class TestSerieICENIngesta(_BaseIngesta):
    """La ingesta horaria guarda los últimos 36 meses del IGP en icen_serie."""

    def test_el_icen_txt_se_baja_una_vez_y_da_ultimo_y_serie(self):
        # ICEN.txt desde 1950 hasta mayo de 2026: 917 filas, como el real
        p, _ = self._recolectar(icen=_meses(1950, 1, 917))
        self.igp_mock.assert_called_once_with()
        self.assertEqual(len(p.icen_serie), 36)
        primero, ultimo = p.icen_serie[0], p.icen_serie[-1]
        self.assertEqual(((primero.anio, primero.mes), (ultimo.anio, ultimo.mes)), ((2023, 6), (2026, 5)))
        self.assertIs(p.icen, ultimo)
        self.assertNotIn("igp", p.fallas)
        self.assertEqual(p.avisos, [])

    def test_igp_caido_no_deja_serie(self):
        p, _ = self._recolectar()   # igp.icen lanza OSError
        self.assertEqual((p.icen, p.icen_serie), (None, []))
        self.assertIn("igp", p.fallas)
        conn, resumen = self._guardar(p)
        self.assertEqual(conn.params(SQL_ICEN_SERIE) + conn.params(SQL_HAY_ICEN_SERIE), [])
        self.assertEqual(resumen["icen_serie"], 0)

    def test_guardar_escribe_la_serie_con_origen_igp_en_orden(self):
        p, _ = self._recolectar(icen=_meses(2023, 1, 41, valor=-0.5))
        conn, resumen = self._guardar(p)
        [filas] = conn.params(SQL_ICEN_SERIE)
        self.assertEqual(len(filas), 36)
        self.assertEqual(filas[0], ("2023-06", -0.45, "Neutra", "IGP"))
        self.assertEqual(filas[-1], ("2026-05", -0.1, "Neutra", "IGP"))
        self.assertEqual([f[0] for f in filas], sorted(f[0] for f in filas))
        self.assertEqual({f[3] for f in filas}, {"IGP"})
        # el último mes también va a indice, como antes
        self.assertEqual(conn.params(SQL_ICEN), [("ICEN", "2026-05", -0.1, "Neutra", "IGP")])
        self.assertEqual((resumen["icen_serie"], resumen["avisos"]), (36, []))

    def test_latido_cuenta_los_meses_escritos_no_los_enviados(self):
        # cada hora se reenvían los mismos 36 meses: si ninguno cambió, el latido dice 0
        p, _ = self._recolectar(icen=_meses(2023, 1, 41))
        conn, resumen = self._guardar(p, escritas=0)
        [filas] = conn.params(SQL_ICEN_SERIE)
        self.assertEqual((len(filas), resumen["icen_serie"]), (36, 0))
        [(_, datos)] = conn.params(SQL_LATIDO)
        self.assertEqual(json.loads(datos)["icen_serie"], 0)
        _, resumen = self._guardar(p, escritas=1)   # p. ej. el IGP corrigió un mes
        self.assertEqual(resumen["icen_serie"], 1)

    def test_mes_futuro_del_icen_txt_no_llega_a_indice_ni_a_la_serie(self):
        # ICEN.txt real hasta 2026-05 más una fila de 2099 (dañada o alterada: se baja por
        # http). Antes era el "último mes": corría la ventana y dejaba fijo el ICEN de indice.
        p, _ = self._recolectar(icen=_meses(1950, 1, 917) + [igp.PuntoICEN(2099, 1, 0.3)])
        self.assertEqual((p.icen.anio, p.icen.mes), (2026, 5))
        self.assertEqual((len(p.icen_serie), p.icen_serie[0].anio, p.icen_serie[0].mes), (36, 2023, 6))
        self.assertEqual(p.avisos, ["igp: 1 filas del ICEN.txt descartadas (mes imposible o futuro, o valor imposible)"])
        conn, _ = self._guardar(p)
        self.assertEqual([x[1] for x in conn.params(SQL_ICEN)], ["2026-05"])
        [filas] = conn.params(SQL_ICEN_SERIE)
        self.assertEqual(max(f[0] for f in filas), "2026-05")

    def test_sin_la_tabla_la_serie_se_salta_y_el_resto_se_guarda(self):
        # migración pendiente: no se intenta el INSERT (tumbaría la transacción entera)
        p, _ = self._recolectar(icen=_meses(2025, 1, 17))
        conn, resumen = self._guardar(p, hay_serie=False)
        self.assertEqual(conn.params(SQL_ICEN_SERIE), [])
        self.assertEqual(len(conn.params(SQL_ICEN)), 1)
        self.assertEqual(len(conn.params(SQL_ESTACION)), 1)
        self.assertEqual(resumen["avisos"], [guardar_mod.AVISO_SIN_SERIE])
        self.assertEqual(resumen["icen_serie"], 0)
        [(_, datos)] = conn.params(SQL_LATIDO)
        self.assertEqual(json.loads(datos)["avisos"], [guardar_mod.AVISO_SIN_SERIE])

    def test_filas_danadas_del_icen_txt_se_descartan_con_aviso(self):
        puntos = _meses(2025, 1, 12) + [igp.PuntoICEN(2026, 13, 0.5), igp.PuntoICEN(2026, 1, float("nan")),
                                        igp.PuntoICEN(2026, 2, 99.0)]
        p, _ = self._recolectar(icen=puntos)
        self.assertEqual((p.icen.anio, p.icen.mes), (2025, 12))   # la basura no es "el último mes"
        self.assertEqual(p.avisos, ["igp: 3 filas del ICEN.txt descartadas (mes imposible o futuro, o valor imposible)"])


class TestConfig(unittest.TestCase):
    def setUp(self):
        config.ajustes.cache_clear()
        self.addCleanup(config.ajustes.cache_clear)

    def test_lista_de_departamentos_de_lluvia(self):
        with mock.patch.dict("os.environ", {"SIMPAC_LLUVIA_DEPTS": " cajamarca, piura ,,"}):
            self.assertEqual(config.ajustes().lluvia_deptos, ("cajamarca", "piura"))

    def test_departamentos_de_lluvia_como_slugs_de_senamhi(self):
        # El .env local traía "Cajamarca": no coincidía con el slug y se guardaban 0 series
        with mock.patch.dict("os.environ", {"SIMPAC_LLUVIA_DEPTS": "Cajamarca, San Martín,la_libertad,MADRE DE DIOS,cajamarca"}):
            self.assertEqual(config.ajustes().lluvia_deptos,
                             ("cajamarca", "san-martin", "la-libertad", "madre-de-dios"))

    def test_dsn_vacio_es_none(self):
        with mock.patch.dict("os.environ", {"SUPABASE_DB_URL": ""}):
            self.assertIsNone(config.ajustes().supabase_db_url)


if __name__ == "__main__":
    unittest.main()
