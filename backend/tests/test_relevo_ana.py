"""
Relevo de ANA (backend/ingesta/relevo_ana.py, tarea 'ana') y el conector de ANA (backend/connectors/ana.py):
la regla de "relevo fresco", la corrida con la BD simulada (el mismo código y el mismo candado que la
ingesta, el latido 'ana' y cada forma en que ANA puede no responder) y el pedido HTTP (plazos, un solo
reintento, qué respuestas son el reporte y cuáles un error: un bloqueo nunca es un reporte vacío). Sin red.
"""
import http.client
import io
import json
import logging
import ssl
import unittest
import urllib.error
import urllib.request
from contextlib import contextmanager
from datetime import datetime, timedelta, timezone
from unittest import mock

from backend import config
from backend.connectors import _http, ana, senamhi
from backend.ingesta import guardar as guardar_mod
from backend.ingesta import recolectar, relevo_ana
from backend.ingesta.guardar import (SQL_ALERTA_RIO, SQL_BORRAR_ALERTAS, SQL_CANDADO, SQL_CAUDAL,
                                     SQL_FECHA_ULTIMA_LECTURA, SQL_HAY_CAUCES, SQL_HAY_ORIGEN, SQL_LATIDO,
                                     SQL_RIO_POR_LA_CIUDAD)
from backend.ingesta.recolectar import MIN_ESTACIONES_ANA
from backend.tests.test_ingesta import _caudal, _Conexion, _normales

AHORA = datetime(2026, 12, 19, 4, 30, tzinfo=timezone.utc)   # 23:30 del 18-12 en Lima
CLAVES_LATIDO = {"caudal", "alertas", "fechas", "fallas", "avisos"}


def _fechas():
    """(ayer, hoy) de Perú, como los pide recolectar._caudal."""
    hoy = datetime.now(senamhi.HORA_PERU).date()
    return hoy - timedelta(days=1), hoy


# ---------------------------------------------------------------------------------------
# Relevo fresco: la regla y la lectura del latido
# ---------------------------------------------------------------------------------------
class TestFresco(unittest.TestCase):
    VENTANA = timedelta(minutes=relevo_ana.RELEVO_FRESCO_MIN)
    BUENO = {"caudal": 140, "alertas": 2, "fechas": {}, "fallas": [], "avisos": [], "escritor": "sifec-worker@pc"}

    def fresco(self, hace_min=30, **cambios):
        return relevo_ana.fresco(AHORA - timedelta(minutes=hace_min), {**self.BUENO, **cambios}, AHORA, self.VENTANA)

    def test_constantes(self):
        self.assertEqual((relevo_ana.SERVICIO, relevo_ana.RELEVO_FRESCO_MIN), ("ana", 90))

    def test_fresco_hasta_90_min(self):
        self.assertTrue(self.fresco(0))
        self.assertTrue(self.fresco(90))
        self.assertFalse(self.fresco(91))

    def test_sin_caudal_o_con_fallas_no_esta_fresco(self):
        self.assertFalse(self.fresco(caudal=None))          # ANA no le respondió
        self.assertFalse(self.fresco(fallas=["ana:2026-12-18"]))
        self.assertFalse(self.fresco(fallas=["ana:2026-12-17"], caudal=140))   # aunque haya escrito
        sin_caudal = {k: v for k, v in self.BUENO.items() if k != "caudal"}
        self.assertFalse(relevo_ana.fresco(AHORA, sin_caudal, AHORA, self.VENTANA))
        # fallas tiene que ser una lista vacía: lo raro no cuenta como fresco
        for fallas in (None, "ana", {}):
            self.assertFalse(self.fresco(fallas=fallas), fallas)
        self.assertTrue(self.fresco(caudal=0))               # respondió y no había lecturas con coordenadas

    def test_resumen_como_texto_o_ilegible(self):
        self.assertTrue(relevo_ana.fresco(AHORA, json.dumps(self.BUENO), AHORA, self.VENTANA))
        for malo in (None, "no es json", "[]", 5):
            self.assertFalse(relevo_ana.fresco(AHORA, malo, AHORA, self.VENTANA), malo)
        self.assertFalse(relevo_ana.fresco(None, self.BUENO, AHORA, self.VENTANA))


class _ConexionLatido:
    """Responde SQL_LATIDO_RELEVO con `fila` (ts, resumen, now() de la BD) o None (no hay latido 'ana')."""

    def __init__(self, fila):
        self.fila, self.registro = fila, []

    def cursor(self):
        return self

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False

    def execute(self, sql, params=None):
        self.registro.append((sql, params))

    def fetchone(self):
        assert self.registro[-1][0] == relevo_ana.SQL_LATIDO_RELEVO, self.registro
        return self.fila


class TestVigente(unittest.TestCase):
    def vigente(self, fila):
        conn = _ConexionLatido(fila)

        @contextmanager
        def falso_conectar():
            yield conn

        with mock.patch.object(relevo_ana, "conectar", falso_conectar):
            return relevo_ana.vigente(), conn

    def test_sql(self):
        # la hora con la que se compara es now() de la BD, la misma que escribió latido.ts
        self.assertEqual(relevo_ana.SQL_LATIDO_RELEVO, "select ts, resumen, now() from latido where servicio = 'ana'")

    def test_fresco_da_escritor_y_hora(self):
        ts = AHORA - timedelta(minutes=40)
        vigente, conn = self.vigente((ts, {"caudal": 140, "fallas": [], "escritor": "sifec-worker@pc-lima"}, AHORA))
        self.assertEqual(vigente, {"relevo": "sifec-worker@pc-lima", "ts": ts.isoformat()})
        self.assertEqual(conn.registro, [(relevo_ana.SQL_LATIDO_RELEVO, None)])
        # sin application_name el escritor llega vacío: va como null
        vigente, _ = self.vigente((ts, {"caudal": 140, "fallas": [], "escritor": ""}, AHORA))
        self.assertIsNone(vigente["relevo"])

    def test_el_relevo_comunitario_no_frena_a_la_ingesta(self):
        # el latido 'ana' que escribe relevo_comunidad.py lleva fuente 'comunidad': aunque esté fresco, vigente no
        # lo da y la ingesta prueba ANA directo igual (lo que llega por los teléfonos lo puede mandar cualquiera)
        ts = AHORA - timedelta(minutes=10)
        resumen = {"caudal": 131, "fallas": [], "escritor": "sifec-railway", "fuente": "comunidad"}
        self.assertIsNone(self.vigente((ts, resumen, AHORA))[0])
        # con otra fuente cualquiera, tampoco; sin la clave (el relevo de siempre), sí
        for fuente in ("", 3, ["comunidad"]):
            with self.subTest(fuente=fuente):
                self.assertIsNone(self.vigente((ts, {**resumen, "fuente": fuente}, AHORA))[0])
        sin_fuente = {k: v for k, v in resumen.items() if k != "fuente"}
        self.assertEqual(self.vigente((ts, sin_fuente, AHORA))[0], {"relevo": "sifec-railway", "ts": ts.isoformat()})
        self.assertEqual(self.vigente((ts, {**resumen, "fuente": None}, AHORA))[0],
                         {"relevo": "sifec-railway", "ts": ts.isoformat()})

    def test_viejo_con_fallas_o_sin_fila_no_vale(self):
        viejo = (AHORA - timedelta(minutes=91), {"caudal": 140, "fallas": []}, AHORA)
        con_fallas = (AHORA - timedelta(minutes=5), {"caudal": None, "fallas": ["ana:2026-12-18"]}, AHORA)
        for fila in (viejo, con_fallas, None):
            self.assertIsNone(self.vigente(fila)[0], fila)


# ---------------------------------------------------------------------------------------
# La tarea 'ana' con ANA y la BD simuladas
# ---------------------------------------------------------------------------------------
class TestRelevo(unittest.TestCase):
    def setUp(self):
        logging.disable(logging.CRITICAL)
        self.addCleanup(logging.disable, logging.NOTSET)

    def correr(self, ayer=None, hoy=None, guardadas=(), hay_cauces=True):
        """
        Corre actualizar() con los reportes de ANA de ayer y hoy (una lista; una excepción = ese pedido falla;
        None = el reporte completo de siempre) y la BD simulada de test_ingesta. Devuelve (conn, resumen, orden):
        orden anota los pedidos a ANA y la conexión, en el orden en que pasaron.
        """
        fecha_ayer, fecha_hoy = _fechas()
        completo = [_caudal("C1", "CAJAMARCA", 25.0)] + _normales()
        respuestas = {fecha_ayer: completo if ayer is None else ayer, fecha_hoy: completo if hoy is None else hoy}
        conn = _Conexion(hay_cauces=hay_cauces, guardadas=guardadas)
        orden = []

        def reporte(fecha):
            orden.append(("ana", fecha))
            r = respuestas[fecha]
            if isinstance(r, BaseException):
                raise r
            return r

        @contextmanager
        def falso_conectar():
            orden.append("conectar")
            yield conn

        with mock.patch.object(ana, "reporte_caudal", side_effect=reporte), \
             mock.patch.object(relevo_ana, "conectar", falso_conectar):
            resumen = relevo_ana.actualizar()
        [(servicio, datos)] = conn.params(SQL_LATIDO)
        self.assertEqual(servicio, "ana")
        self.assertEqual(json.loads(datos), resumen)
        self.assertEqual(set(resumen), CLAVES_LATIDO)
        return conn, resumen, orden

    def assertNadaDeANA(self, conn, resumen):
        """Ni lecturas ni alertas de ríos: con ANA sin responder no se toca nada; el latido lo dice."""
        for sql in (SQL_HAY_ORIGEN, SQL_CAUDAL, SQL_FECHA_ULTIMA_LECTURA, SQL_BORRAR_ALERTAS, SQL_ALERTA_RIO):
            self.assertEqual(conn.params(sql), [], sql)
        self.assertEqual((resumen["caudal"], resumen["alertas"]), (None, None))
        self.assertTrue(resumen["fallas"])
        self.assertEqual([s for s, _ in conn.registro], [SQL_CANDADO, SQL_LATIDO])

    def test_corrida_normal(self):
        ayer, hoy = _fechas()
        conn, resumen, orden = self.correr()
        # la red antes de abrir la conexión: ninguna transacción espera a ANA
        self.assertEqual(orden, [("ana", ayer), ("ana", hoy), "conectar"])
        # una sola transacción: el candado de la ingesta primero, el latido al final
        sentencias = [s for s, _ in conn.registro]
        # (antes de escribir, si lectura_caudal ya tiene la columna origen del relevo comunitario)
        self.assertEqual(sentencias, [SQL_CANDADO, SQL_HAY_ORIGEN, SQL_CAUDAL, SQL_FECHA_ULTIMA_LECTURA,
                                      SQL_BORRAR_ALERTAS, SQL_BORRAR_ALERTAS, SQL_HAY_CAUCES, SQL_RIO_POR_LA_CIUDAD,
                                      SQL_ALERTA_RIO, SQL_LATIDO])
        self.assertEqual(resumen, {"caudal": 1 + MIN_ESTACIONES_ANA, "alertas": 1,
                                   "fechas": {ayer.isoformat(): "completo", hoy.isoformat(): "completo"},
                                   "fallas": [], "avisos": []})
        # las mismas reglas que la ingesta: las dos familias, la purga de SIN_DATOS_HORAS y en_capital
        self.assertEqual([(t, h) for t, _, h in conn.params(SQL_BORRAR_ALERTAS)],
                         [("caudal", guardar_mod.SIN_DATOS_HORAS), ("nivel_bajo", guardar_mod.SIN_DATOS_HORAS)])
        [filas] = conn.params(SQL_ALERTA_RIO)
        self.assertEqual([(f[0], f[1], f[2], f[3]) for f in filas], [("caudal", "C1 (Rio)", "Cajamarca", "emergencia")])
        # en_capital: a ~59 km de Cajamarca se pregunta por el trazo de su río, que no pasa por la ciudad
        self.assertEqual(conn.params(SQL_RIO_POR_LA_CIUDAD), [("Rio", "C1", -78.5127, -7.1617, 10000.0)])
        self.assertIs(filas[0][9], False)

    def test_candado_de_la_ingesta(self):
        # el mismo candado que guardar.py: un relevo en un worker y una ingesta en otro van en serie
        self.assertEqual(SQL_CANDADO, "select pg_advisory_xact_lock(hashtext('ingesta'))")
        for ayer in (None, OSError("ANA caído")):
            conn, _, _ = self.correr(ayer=ayer, hoy=ayer)
            self.assertEqual(conn.registro[0], (SQL_CANDADO, None))
            self.assertEqual([s for s, _ in conn.registro].count(SQL_CANDADO), 1)

    def test_mismo_codigo_que_la_ingesta(self):
        # una sola ruta de escritura para ANA (sin SQL duplicado): la ingesta y el relevo llaman a escribir_ana
        espia = mock.Mock(wraps=guardar_mod.escribir_ana)
        with mock.patch.object(guardar_mod, "escribir_ana", espia):
            conn, _, _ = self.correr()
            self.assertEqual(espia.call_count, 1)

            @contextmanager
            def falso_conectar():
                yield _Conexion()

            with mock.patch.object(guardar_mod, "conectar", falso_conectar):
                guardar_mod.guardar(recolectar.Pasada())
            self.assertEqual(espia.call_count, 2)

    def test_ana_caida_no_toca_nada(self):
        ayer, hoy = _fechas()
        prohibido = urllib.error.HTTPError(ana.URL, 403, "Forbidden", {}, io.BytesIO(b""))
        self.addCleanup(prohibido.close)
        conn, resumen, _ = self.correr(ayer=urllib.error.URLError(TimeoutError("timed out")), hoy=prohibido)
        self.assertNadaDeANA(conn, resumen)
        self.assertEqual(resumen["fechas"], {ayer.isoformat(): "error", hoy.isoformat(): "error"})
        self.assertEqual(resumen["fallas"], [f"ana:{ayer}", f"ana:{hoy}"])
        # el motivo de cada pedido va al latido
        self.assertEqual(resumen["avisos"], [f"ana {ayer}: URLError: <urlopen error timed out>",
                                             f"ana {hoy}: HTTPError: HTTP Error 403: Forbidden"])

    def test_casi_vacio_en_las_dos_fechas_no_toca_nada(self):
        ayer, hoy = _fechas()
        casi = [_caudal("C1", "Loreto", 25.0)] + _normales(MIN_ESTACIONES_ANA - 2)
        conn, resumen, _ = self.correr(ayer=casi, hoy=[])
        self.assertNadaDeANA(conn, resumen)
        self.assertEqual(resumen["fechas"], {ayer.isoformat(): "vacio", hoy.isoformat(): "vacio"})
        self.assertEqual(resumen["fallas"], [f"ana:{ayer}:vacio", f"ana:{hoy}:vacio"])

    def test_hoy_caido_con_ayer_completo_no_toca_nada(self):
        ayer, hoy = _fechas()
        conn, resumen, _ = self.correr(hoy=ConnectionResetError("reset"))
        self.assertNadaDeANA(conn, resumen)
        self.assertEqual(resumen["fechas"], {ayer.isoformat(): "completo", hoy.isoformat(): "error"})
        self.assertEqual(resumen["fallas"], [f"ana:{hoy}"])

    def test_de_madrugada_el_de_hoy_vacio_no_es_falla(self):
        ayer, hoy = _fechas()
        conn, resumen, _ = self.correr(hoy=[])
        self.assertEqual((resumen["fallas"], resumen["caudal"]), ([], 1 + MIN_ESTACIONES_ANA))
        self.assertEqual(resumen["fechas"], {ayer.isoformat(): "completo", hoy.isoformat(): "vacio"})
        self.assertEqual(len(conn.params(SQL_CAUDAL)), 1)

    def test_ayer_caido_y_hoy_completo_escribe_con_la_falla(self):
        # respondió (hoy completo) pero no está "fresco": la ingesta vuelve a intentar ANA por su lado
        ayer, hoy = _fechas()
        conn, resumen, _ = self.correr(ayer=OSError("caído"))
        self.assertEqual((resumen["caudal"], resumen["alertas"], resumen["fallas"]),
                         (1 + MIN_ESTACIONES_ANA, 1, [f"ana:{ayer}"]))
        self.assertFalse(relevo_ana.fresco(AHORA, resumen, AHORA, timedelta(minutes=90)))

    def test_estacion_que_hoy_ya_midio_no_se_toca(self):
        # la guarda de lecturas_atrasadas: C1 ya tenía lectura de hoy y solo vino la de ayer
        ayer, hoy = _fechas()
        reporte_ayer = [_caudal("C1", "Loreto", 25.0)] + _normales()
        conn, resumen, _ = self.correr(ayer=reporte_ayer, hoy=[], guardadas=[("C1", "Rio", hoy, "07:00")])
        self.assertEqual(resumen["alertas"], 0)
        self.assertEqual(conn.params(SQL_ALERTA_RIO), [])
        for _, refs, _ in conn.params(SQL_BORRAR_ALERTAS):
            self.assertNotIn("C1 (Rio)", refs)
        self.assertEqual(resumen["avisos"], ["ana: 1 estaciones ya tenían una lectura más nueva que la de este "
                                             "reporte: sus alertas no se tocaron"])

    def test_sin_supabase_db_url_falla_como_las_demas_tareas(self):
        config.ajustes.cache_clear()
        self.addCleanup(config.ajustes.cache_clear)
        with mock.patch.dict("os.environ", {"SUPABASE_DB_URL": ""}), \
             mock.patch.object(ana, "reporte_caudal", return_value=[]), \
             self.assertRaisesRegex(RuntimeError, "Falta SUPABASE_DB_URL"):
            relevo_ana.actualizar()

    def test_una_falla_de_la_bd_no_se_traga(self):
        # sin latido nuevo (va en la misma transacción): a los 90 min la ingesta vuelve a leer ANA
        @contextmanager
        def conectar_caido():
            raise OSError("la BD no responde")
            yield   # pragma: no cover

        with mock.patch.object(ana, "reporte_caudal", return_value=_normales()), \
             mock.patch.object(relevo_ana, "conectar", conectar_caido), self.assertRaises(OSError):
            relevo_ana.actualizar()


# ---------------------------------------------------------------------------------------
# Conector de ANA: el pedido HTTP y lo que cuenta como reporte
# ---------------------------------------------------------------------------------------
def _fila(estacion="Chilete", valor="    80.00"):
    return {"__type": "SNIRH.BE.BERptCaudal", "ESTACION": estacion, "RIO": "Jequetepeque",
            "DEPARTAMENTO": "Cajamarca", "PROVINCIA": "Contumazá", "DISTRITO": "Chilete", "OPERADOR": "ANA",
            "VALOR": valor, "UNIDADMEDIDA": "m³/s", "UALERTA": "    70.00", "UEMERGENCIA": "   120.00",
            "TENDENCIA": "Ascendente", "HORA": "22:00", "LATITUD": " -7.2214", "LONGITUD": "-78.8481"}


class _Respuesta:
    """Lo que devuelve urllib al abrir: headers.get, read(n) y with."""

    def __init__(self, cuerpo: bytes, tipo="application/json; charset=utf-8", largo=None):
        self.cuerpo = cuerpo
        self.headers = {"Content-Type": tipo, "Content-Length": str(len(cuerpo) if largo is None else largo)}

    def read(self, n=-1):
        return self.cuerpo if n is None or n < 0 else self.cuerpo[:n]

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False


def _json(datos) -> _Respuesta:
    return _Respuesta(json.dumps(datos).encode("utf-8"))


def _http_error(codigo, cuerpo=b"") -> urllib.error.HTTPError:
    return urllib.error.HTTPError(ana.URL, codigo, "simulado", {}, io.BytesIO(cuerpo))


class _Red:
    """El _abrir de mentira: responde (o lanza) en orden y anota cada pedido."""

    def __init__(self, *respuestas):
        self.respuestas, self.pedidos = list(respuestas), []

    def __call__(self, req):
        self.pedidos.append(req)
        r = self.respuestas.pop(0)
        if isinstance(r, BaseException):
            raise r
        return r


class TestConectorANA(unittest.TestCase):
    FECHA = datetime(2026, 12, 18).date()

    def setUp(self):
        logging.disable(logging.WARNING)   # el conector avisa de cada reintento simulado
        self.addCleanup(logging.disable, logging.NOTSET)

    def pedir(self, *respuestas):
        """(filas o la excepción, red, esperas)."""
        red = _Red(*respuestas)
        with mock.patch.object(ana, "_abrir", red), mock.patch.object(ana, "_dormir") as dormir:
            try:
                resultado = ana.reporte_caudal(self.FECHA)
            except Exception as e:
                resultado = e
        return resultado, red, [c.args for c in dormir.call_args_list]

    def test_el_pedido(self):
        filas, red, _ = self.pedir(_json({"d": [_fila()]}))
        [req] = red.pedidos
        self.assertEqual((req.get_method(), req.full_url), ("POST", ana.URL))
        self.assertEqual(req.data, b'{pTipoRPT:1, pFecha:"18/12/2026",pCodAAA:"00",pCodALA:"00",pCodUbigeo:"00"}')
        self.assertEqual(req.get_header("Content-type"), "application/json; charset=UTF-8")
        self.assertEqual(req.get_header("User-agent"), _http.USER_AGENT)
        [c] = filas
        self.assertEqual((c.estacion, c.valor, c.umbral_alerta, c.umbral_emergencia, c.lat, c.lon, c.estado),
                         ("Chilete", 80.0, 70.0, 120.0, -7.2214, -78.8481, "alerta"))

    def test_lista_o_d_del_asmx(self):
        for cuerpo in ([_fila()], {"d": [_fila()]}, {"d": json.dumps([_fila()])}):
            with self.subTest(cuerpo=type(cuerpo).__name__):
                filas, red, esperas = self.pedir(_json(cuerpo))
                self.assertEqual([c.estacion for c in filas], ["Chilete"])
                self.assertEqual((len(red.pedidos), esperas), (1, []))

    def test_lista_vacia_vale(self):
        # lo que ANA responde para una fecha sin lecturas (el reporte de hoy, de madrugada)
        for cuerpo in ({"d": []}, []):
            filas, _, _ = self.pedir(_json(cuerpo))
            self.assertEqual(filas, [])

    def test_lo_que_no_es_el_reporte_es_error_y_no_se_reintenta(self):
        casos = [{"d": None}, {"d": {}}, {"d": "no es json"}, {"Message": "Error interno"}, {}, "texto", 5,
                 [1, 2], [_fila(), "x"], [{"OTRA": 1}], [{"ESTACION": "X"}], {"d": [{"VALOR": "1.0"}]}]
        for cuerpo in casos:
            with self.subTest(cuerpo=cuerpo):
                error, red, esperas = self.pedir(_json(cuerpo))
                self.assertIsInstance(error, ValueError)
                self.assertEqual((len(red.pedidos), esperas), (1, []))

    def test_pagina_html_es_error(self):
        # un bloqueo o un error del servidor con 200: nunca un reporte vacío
        html = _Respuesta(b"<html><body>Acceso denegado</body></html>", tipo="text/html; charset=utf-8")
        error, red, esperas = self.pedir(html)
        self.assertIsInstance(error, ValueError)
        self.assertEqual(str(error), "ANA respondió algo que no es JSON (text/html; charset=utf-8)")
        self.assertEqual((len(red.pedidos), esperas), (1, []))

    def test_4xx_no_se_reintenta(self):
        for codigo in (400, 403, 404, 429):
            with self.subTest(codigo=codigo):
                error, red, esperas = self.pedir(_http_error(codigo, b"<html>Forbidden</html>"))
                self.assertIsInstance(error, urllib.error.HTTPError)
                self.assertEqual((error.code, len(red.pedidos), esperas), (codigo, 1, []))

    def test_timeout_y_despues_responde(self):
        filas, red, esperas = self.pedir(urllib.error.URLError(TimeoutError("timed out")), _json({"d": [_fila()]}))
        self.assertEqual(len(filas), 1)
        self.assertEqual((len(red.pedidos), esperas), (2, [(ana.ESPERA_S,)]))

    def test_un_solo_reintento(self):
        transitorias = [urllib.error.URLError(TimeoutError("timed out")), TimeoutError("timed out"),
                        ConnectionResetError(10054, "reset"), http.client.RemoteDisconnected("cerró"),
                        _http_error(503), _http_error(500)]
        for falla in transitorias:
            with self.subTest(falla=repr(falla)):
                filas, red, esperas = self.pedir(falla, _json({"d": [_fila()]}))
                self.assertEqual((len(filas), len(red.pedidos), esperas), (1, 2, [(ana.ESPERA_S,)]))
                error, red, esperas = self.pedir(falla, falla)
                self.assertIs(error, falla)
                self.assertEqual((len(red.pedidos), esperas), (2, [(ana.ESPERA_S,)]))

    def test_certificado_que_no_se_verifica_no_se_reintenta(self):
        falla = urllib.error.URLError(ssl.SSLCertVerificationError("certificate verify failed"))
        error, red, esperas = self.pedir(falla)
        self.assertIs(error, falla)
        self.assertEqual((len(red.pedidos), esperas), (1, []))

    def test_descarga_incompleta_se_reintenta(self):
        cortada = _Respuesta(json.dumps({"d": [_fila()]}).encode()[:40], largo=500)
        filas, red, _ = self.pedir(cortada, _json({"d": [_fila()]}))
        self.assertEqual((len(filas), len(red.pedidos)), (1, 2))

    def test_topes(self):
        with mock.patch.object(ana, "MAX_FILAS", 2):
            error, red, _ = self.pedir(_json({"d": [_fila(), _fila("B"), _fila("C")]}))
            self.assertIsInstance(error, ValueError)
            self.assertIn("3 filas (más de 2)", str(error))
            self.assertEqual(len(red.pedidos), 1)
        with mock.patch.object(ana, "MAX_BYTES", 100):
            error, red, _ = self.pedir(_json({"d": [_fila(), _fila("B")]}))
            self.assertIsInstance(error, ValueError)
            self.assertEqual(len(red.pedidos), 1)

    def test_cuenta_por_fecha_en_el_log(self):
        logging.disable(logging.NOTSET)
        with mock.patch.object(ana, "_abrir", _Red(_json({"d": [_fila(), _fila("B", valor="s.d.")]}))), \
             self.assertLogs(ana.log, "INFO") as registro:
            ana.reporte_caudal(self.FECHA)
        self.assertIn("ANA caudales 18/12/2026: 2 filas, 1 con dato", registro.output[-1])

    def test_plazos(self):
        self.assertEqual((ana.CONECTAR_S, ana.LEER_S, ana.INTENTOS, ana.MAX_FILAS), (10, 60, 2, 5000))
        # _abrir: el opener propio con el plazo de conexión
        req = urllib.request.Request(ana.URL)
        with mock.patch.object(ana, "_ABRIDOR") as abridor:
            ana._abrir(req)
        abridor.open.assert_called_once_with(req, timeout=ana.CONECTAR_S)
        self.assertTrue(any(isinstance(h, ana._ManejadorANA) for h in ana._ABRIDOR.handlers))
        self.assertFalse(any(type(h) is urllib.request.HTTPSHandler for h in ana._ABRIDOR.handlers))
        # el manejador usa la conexión de dos plazos y el contexto TLS de _http (certificado verificado)
        with mock.patch.object(ana._ManejadorANA, "do_open") as do_open:
            ana._ManejadorANA().https_open(req)
        do_open.assert_called_once_with(ana._ConexionANA, req, context=_http._CTX)

        # conectada (TCP y TLS con el timeout de la conexión), el socket pasa a LEER_S
        def falso_connect(conexion):
            conexion.sock = mock.Mock()

        with mock.patch.object(http.client.HTTPSConnection, "connect", falso_connect):
            c = ana._ConexionANA("snirh.ana.gob.pe", timeout=ana.CONECTAR_S, context=_http._CTX)
            c.connect()
        self.assertEqual(c.timeout, ana.CONECTAR_S)
        c.sock.settimeout.assert_called_once_with(ana.LEER_S)


class TestBloqueoEsError(unittest.TestCase):
    """Un bloqueo (conexión cortada, 403, una página HTML) llega a la regla como 'error', nunca como 'vacio'."""

    def setUp(self):
        logging.disable(logging.CRITICAL)
        self.addCleanup(logging.disable, logging.NOTSET)

    def test_bloqueos(self):
        ayer, hoy = _fechas()
        bloqueos = {
            "conexión reseteada": lambda: ConnectionResetError(10054, "reset"),
            "timeout al conectar": lambda: urllib.error.URLError(TimeoutError("timed out")),
            "403": lambda: _http_error(403, b"<html>Forbidden</html>"),
            "página HTML": lambda: _Respuesta(b"<!DOCTYPE html><html>bloqueado</html>", tipo="text/html"),
            "d null": lambda: _json({"d": None}),
        }
        for nombre, bloqueo in bloqueos.items():
            with self.subTest(bloqueo=nombre):
                def abrir(req):
                    r = bloqueo()
                    if isinstance(r, BaseException):
                        raise r
                    return r

                with mock.patch.object(ana, "_abrir", abrir), mock.patch.object(ana, "_dormir"):
                    p = recolectar.recolectar_ana()
                self.assertIsNone(p.caudales)
                self.assertEqual(p.ana_fechas, {ayer.isoformat(): "error", hoy.isoformat(): "error"})
                self.assertEqual(p.fallas, [f"ana:{ayer}", f"ana:{hoy}"])
                self.assertEqual(len(p.avisos), 2)


if __name__ == "__main__":
    unittest.main()
