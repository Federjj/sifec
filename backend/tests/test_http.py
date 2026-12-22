"""_http: TLS estricto, descargas con tope (también comprimidas) y reintentos."""
import gzip
import http.client
import http.server
import io
import logging
import socketserver
import ssl
import threading
import unittest
import urllib.error
from unittest import mock

from backend.connectors import _http


class _Handler(http.server.BaseHTTPRequestHandler):
    """Anuncia 1000 bytes; en /corto manda solo 500 y corta la conexión."""

    def do_GET(self):
        corto = self.path.startswith("/corto")
        self.send_response(200)
        self.send_header("Content-Length", "1000")
        self.end_headers()
        self.wfile.write(b"x" * (500 if corto else 1000))
        if corto:
            self.close_connection = True

    def log_message(self, *args):
        pass


class TestTLS(unittest.TestCase):
    def test_certificado_siempre_verificado(self):
        self.assertEqual(_http._CTX.verify_mode, ssl.CERT_REQUIRED)
        self.assertTrue(_http._CTX.check_hostname)
        self.assertFalse(hasattr(_http, "_CTX_NOVERIFY"))


class TestDescargas(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.srv = socketserver.TCPServer(("127.0.0.1", 0), _Handler)
        cls.base = f"http://127.0.0.1:{cls.srv.server_address[1]}"
        threading.Thread(target=cls.srv.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.srv.shutdown()
        cls.srv.server_close()

    def test_bytes_completos(self):
        self.assertEqual(_http.get_bytes(self.base + "/f.zip"), b"x" * 1000)

    def test_tope_holgado(self):
        self.assertEqual(len(_http.get_bytes(self.base + "/f.zip", max_bytes=2000)), 1000)

    def test_tope_excedido(self):
        with self.assertRaises(ValueError):
            _http.get_bytes(self.base + "/f.zip", max_bytes=500)

    def test_cortado_con_tope_es_reintentable(self):
        with self.assertRaises(ConnectionError):
            _http.get_bytes(self.base + "/corto", max_bytes=2000)

    def test_cortado_sin_tope(self):
        with self.assertRaises(http.client.IncompleteRead):
            _http.get_bytes(self.base + "/corto")

    def test_get_texto(self):
        self.assertEqual(_http.get(self.base + "/f"), "x" * 1000)


_CONTENIDO = b'{"type":"FeatureCollection","features":[]}' * 100


class _HandlerGzip(http.server.BaseHTTPRequestHandler):
    """Como la GeoServer de SENAMHI: gzip con Transfer-Encoding chunked, sin Content-Length."""

    protocol_version = "HTTP/1.1"
    pedidos: list = []   # Accept-Encoding de cada pedido, en orden

    def do_GET(self):
        type(self).pedidos.append(self.headers.get("Accept-Encoding"))
        comprimido = gzip.compress(_CONTENIDO)
        ruta = self.path.split("?")[0]
        if ruta == "/plano":                 # ignora Accept-Encoding
            return self._enviar(_CONTENIDO, largo=True)
        if ruta == "/con-largo":
            return self._enviar(comprimido, largo=True, codificacion="gzip")
        if ruta == "/cortado":               # el gzip entero no llegó, pero el Content-Length lo cumple
            return self._enviar(comprimido[:-30], largo=True, codificacion="gzip")
        if ruta == "/chunked-cortado":       # se corta antes del último trozo
            return self._enviar(comprimido, codificacion="gzip", cortar=True)
        if ruta == "/bomba":
            return self._enviar(gzip.compress(b"0" * 1_000_000), codificacion="gzip")
        if ruta == "/roto":
            return self._enviar(b"esto no es gzip", largo=True, codificacion="gzip")
        if ruta == "/de-mas":
            return self._enviar(comprimido + b"basura", largo=True, codificacion="gzip")
        if ruta == "/br":
            return self._enviar(b"\x1b\x00", largo=True, codificacion="br")
        return self._enviar(comprimido, codificacion="gzip")

    def _enviar(self, cuerpo, largo=False, codificacion=None, cortar=False):
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        if codificacion:
            self.send_header("Content-Encoding", codificacion)
        if largo:
            self.send_header("Content-Length", str(len(cuerpo)))
        else:
            self.send_header("Transfer-Encoding", "chunked")
        self.send_header("Connection", "close")
        self.end_headers()
        if largo:
            self.wfile.write(cuerpo)
        else:
            mitad = len(cuerpo) // 2
            for trozo in (cuerpo[:mitad], cuerpo[mitad:]):
                self.wfile.write(b"%x\r\n%s\r\n" % (len(trozo), trozo))
                if cortar:
                    break
            else:
                self.wfile.write(b"0\r\n\r\n")
        self.close_connection = True

    def log_message(self, *args):
        pass


class TestDescargasGzip(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.srv = socketserver.TCPServer(("127.0.0.1", 0), _HandlerGzip)
        cls.base = f"http://127.0.0.1:{cls.srv.server_address[1]}"
        threading.Thread(target=cls.srv.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.srv.shutdown()
        cls.srv.server_close()

    def setUp(self):
        _HandlerGzip.pedidos.clear()

    def test_chunked_sin_content_length(self):
        self.assertEqual(_http.get_bytes_gzip(self.base + "/ows?a=1", 10_000), _CONTENIDO)
        self.assertEqual(_HandlerGzip.pedidos, ["gzip"])

    def test_con_content_length(self):
        self.assertEqual(_http.get_bytes_gzip(self.base + "/con-largo", 10_000), _CONTENIDO)

    def test_servidor_que_no_comprime(self):
        self.assertEqual(_http.get_bytes_gzip(self.base + "/plano", 10_000), _CONTENIDO)

    def test_el_tope_vale_para_lo_descomprimido(self):
        with self.assertRaises(ValueError):
            _http.get_bytes_gzip(self.base + "/bomba", 10_000)
        with self.assertRaises(ValueError):
            _http.get_bytes_gzip(self.base + "/ows", len(_CONTENIDO) - 1)

    def test_gzip_cortado_es_reintentable(self):
        with self.assertRaises(ConnectionError):
            _http.get_bytes_gzip(self.base + "/cortado", 10_000)
        with self.assertRaises(http.client.IncompleteRead):
            _http.get_bytes_gzip(self.base + "/chunked-cortado", 10_000)

    def test_datos_que_no_son_gzip(self):
        for ruta in ("/roto", "/de-mas", "/br"):
            with self.subTest(ruta), self.assertRaises(ValueError):
                _http.get_bytes_gzip(self.base + ruta, 10_000)

    def test_los_demas_pedidos_no_piden_compresion(self):
        # get y get_bytes devuelven el cuerpo tal cual: siguen con el 'identity' que pone http.client
        _http.get_bytes(self.base + "/plano", 10_000)
        _http.get(self.base + "/plano")
        self.assertEqual(_HandlerGzip.pedidos, ["identity", "identity"])


def _falla_n_veces(*errores):
    """Función que lanza los errores dados, en orden, y luego devuelve 'ok'."""
    estado = {"llamadas": 0}

    def fn():
        estado["llamadas"] += 1
        if estado["llamadas"] <= len(errores):
            raise errores[estado["llamadas"] - 1]
        return "ok"
    return fn, estado


@mock.patch.object(_http.time, "sleep", lambda s: None)
class TestReintentos(unittest.TestCase):
    def setUp(self):
        logging.disable(logging.CRITICAL)
        self.addCleanup(logging.disable, logging.NOTSET)

    def _http_error(self, codigo):
        e = urllib.error.HTTPError("http://x", codigo, "x", {}, io.BytesIO(b""))
        self.addCleanup(e.close)
        return e

    def test_red_y_descarga_cortada_se_reintentan(self):
        fn, st = _falla_n_veces(OSError("red"), http.client.IncompleteRead(b""))
        self.assertEqual(_http.con_reintentos(fn), "ok")
        self.assertEqual(st["llamadas"], 3)

    def test_5xx_se_reintenta(self):
        fn, st = _falla_n_veces(self._http_error(503))
        self.assertEqual(_http.con_reintentos(fn), "ok")
        self.assertEqual(st["llamadas"], 2)

    def test_4xx_no_se_reintenta(self):
        fn, st = _falla_n_veces(self._http_error(404))
        with self.assertRaises(urllib.error.HTTPError):
            _http.con_reintentos(fn)
        self.assertEqual(st["llamadas"], 1)

    def test_error_de_datos_no_se_reintenta(self):
        fn, st = _falla_n_veces(ValueError("sin zip"))
        with self.assertRaises(ValueError):
            _http.con_reintentos(fn)
        self.assertEqual(st["llamadas"], 1)

    def test_se_rinde_tras_3_intentos(self):
        fn, st = _falla_n_veces(OSError("a"), OSError("b"), OSError("c"))
        with self.assertRaises(OSError):
            _http.con_reintentos(fn)
        self.assertEqual(st["llamadas"], 3)



class TestServidorCaido(unittest.TestCase):
    """Un servidor que no deja conectar (bloqueado desde Railway) cuesta dos intentos cortos, no minutos."""

    URL = "http://servicios.bloqueado.test/api/avisos"

    def setUp(self):
        _http.olvidar_caidos()
        self.addCleanup(_http.olvidar_caidos)
        self.reloj = [1000.0]
        p = mock.patch.object(_http, "_reloj", lambda: self.reloj[0])
        p.start()
        self.addCleanup(p.stop)
        self.intentos = []

    def _sin_conexion(self, error=TimeoutError("timed out")):
        def conectar(conexion):
            self.intentos.append((conexion.host, conexion.timeout))
            raise error
        return mock.patch.object(http.client.HTTPConnection, "connect", conectar)

    def test_conectar_tiene_su_propio_plazo(self):
        with self._sin_conexion(), self.assertRaises(urllib.error.URLError):
            _http.get(self.URL)
        self.assertEqual(self.intentos, [("servicios.bloqueado.test", _http.CONECTAR_S)])
        self.assertLess(_http.CONECTAR_S, _http.TIMEOUT)

    def test_a_la_segunda_conexion_agotada_ya_no_se_pide(self):
        with self._sin_conexion(), mock.patch.object(_http.time, "sleep") as dormir:
            with self.assertRaises(urllib.error.URLError):
                _http.con_reintentos(_http.get_bytes, self.URL, 1000)
            self.assertEqual(len(self.intentos), 2)          # no tres
            self.assertEqual(dormir.call_count, 1)           # ni una espera después del segundo
            with self.assertRaises(_http.ServidorCaido) as e:
                _http.con_reintentos(_http.get_bytes, self.URL, 1000)
            self.assertIn("servicios.bloqueado.test no responde", str(e.exception))
            self.assertEqual(len(self.intentos), 2)          # ni tocó la red
        self.assertTrue(_http.caido("servicios.bloqueado.test"))
        self.assertFalse(_http.caido("idesep.bloqueado.test"))   # los demás servidores siguen

    def test_pasado_el_plazo_se_prueba_una_vez(self):
        with self._sin_conexion(), mock.patch.object(_http.time, "sleep"):
            with self.assertRaises(urllib.error.URLError):
                _http.con_reintentos(_http.get, self.URL)
            self.reloj[0] += _http.CAIDO_S + 1
            with self.assertRaises(urllib.error.URLError):
                _http.con_reintentos(_http.get, self.URL)
            self.assertEqual(len(self.intentos), 3)          # un solo intento más y vuelve a quedar caído
        self.assertTrue(_http.caido("servicios.bloqueado.test"))

    def test_un_rechazo_no_lo_da_por_caido(self):
        # responde al toque: no cuesta tiempo y puede ser un reinicio del servidor
        with self._sin_conexion(ConnectionRefusedError("rechazada")), mock.patch.object(_http.time, "sleep"):
            with self.assertRaises(urllib.error.URLError):
                _http.con_reintentos(_http.get, self.URL)
        self.assertEqual(len(self.intentos), _http.INTENTOS)
        self.assertFalse(_http.caido("servicios.bloqueado.test"))

    def test_al_conectar_se_olvida_lo_anterior(self):
        srv = socketserver.TCPServer(("127.0.0.1", 0), _Handler)
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        self.addCleanup(srv.server_close)
        self.addCleanup(srv.shutdown)
        _http._anotar_agotada("127.0.0.1")
        self.assertEqual(len(_http.get_bytes(f"http://127.0.0.1:{srv.server_address[1]}/f")), 1000)
        _http._anotar_agotada("127.0.0.1")
        self.assertFalse(_http.caido("127.0.0.1"))           # no fueron seguidas

    def test_con_varios_hilos(self):
        # el inventario de SENAMHI son 24 páginas con 8 hilos: las que empiezan después no esperan
        with self._sin_conexion():
            def pedir():
                try:
                    _http.get(self.URL)
                except OSError:
                    pass
            for _ in range(3):
                hilos = [threading.Thread(target=pedir) for _ in range(8)]
                [h.start() for h in hilos]
                [h.join() for h in hilos]
        self.assertLessEqual(len(self.intentos), 8)


if __name__ == "__main__":
    unittest.main()
