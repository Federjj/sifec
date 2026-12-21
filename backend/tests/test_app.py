"""
API (backend/app.py): CORS cerrado a los orígenes de la web (SIMPAC_CORS_ORIGENES; plan de
seguridad), GET /health igual que siempre (healthcheck de Railway), GET /health/datos y las claves
nuevas de GET /api/snapshot, también con el respaldo que se sirve con Supabase caído. Sin Redis ni
red: redis se carga con un stub si no está instalado y la
app se ejercita con el cliente de pruebas de FastAPI (sin lifespan, así no abre ninguna conexión);
Redis y la lectura de Supabase se simulan.
"""
import importlib
import importlib.util
import json
import sys
import types
import unittest
from datetime import datetime, timedelta, timezone
from unittest import mock

from backend import config

HAY_FASTAPI = importlib.util.find_spec("fastapi") is not None and importlib.util.find_spec("httpx") is not None


def _importar_app():
    """backend.app con redis de mentira si no está instalado (la API solo lo usa al arrancar)."""
    stubs = {}
    if importlib.util.find_spec("redis") is None:
        redis, redis_asyncio = types.ModuleType("redis"), types.ModuleType("redis.asyncio")
        redis_asyncio.Redis, redis_asyncio.from_url = object, lambda *a, **k: None
        redis.asyncio = redis_asyncio
        stubs = {"redis": redis, "redis.asyncio": redis_asyncio}
    with mock.patch.dict(sys.modules, stubs):
        sys.modules.pop("backend.app", None)
        return importlib.import_module("backend.app")


class TestOrigenesCors(unittest.TestCase):
    def test_lista_separada_por_comas(self):
        self.assertEqual(config.origenes_cors("https://sifec.pe, http://localhost:8080/ ,,"),
                         ("https://sifec.pe", "http://localhost:8080"))

    def test_vacio_o_comodin_dan_los_de_desarrollo(self):
        for texto in (None, "", " , ", "*", "*, *"):
            self.assertEqual(config.origenes_cors(texto), config.CORS_ORIGENES_DEFECTO, repr(texto))
        self.assertIn("http://localhost:8080", config.CORS_ORIGENES_DEFECTO)
        self.assertIn("capacitor://localhost", config.CORS_ORIGENES_DEFECTO)

    def test_desde_el_entorno(self):
        config.ajustes.cache_clear()
        self.addCleanup(config.ajustes.cache_clear)
        with mock.patch.dict("os.environ", {"SIMPAC_CORS_ORIGENES": "https://sifec.pe"}):
            self.assertEqual(config.ajustes().cors_origenes, ("https://sifec.pe",))
        config.ajustes.cache_clear()
        with mock.patch.dict("os.environ", {"SIMPAC_CORS_ORIGENES": ""}):
            self.assertEqual(config.ajustes().cors_origenes, config.CORS_ORIGENES_DEFECTO)


@unittest.skipUnless(HAY_FASTAPI, "fastapi y httpx no están instalados")
class TestCors(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        from fastapi.testclient import TestClient
        config.ajustes.cache_clear()
        with mock.patch.dict("os.environ", {"SIMPAC_CORS_ORIGENES": ""}):
            cls.app = _importar_app()
        config.ajustes.cache_clear()
        cls.cliente = TestClient(cls.app.app)     # sin `with`: no corre el lifespan (ni abre Redis)

    def test_origen_de_la_web_si(self):
        r = self.cliente.get("/health", headers={"Origin": "http://localhost:8080"})
        self.assertEqual(r.status_code, 200)
        self.assertEqual(r.headers.get("access-control-allow-origin"), "http://localhost:8080")
        self.assertEqual(r.json(), {"ok": True, "service": "sifec-api"})

    def test_otro_origen_no(self):
        r = self.cliente.get("/health", headers={"Origin": "https://ejemplo.com"})
        self.assertEqual(r.status_code, 200)              # la API responde igual; el navegador es el que no entrega
        self.assertNotIn("access-control-allow-origin", r.headers)

    def test_preflight_solo_get(self):
        cabeceras = {"Origin": "http://localhost:5173", "Access-Control-Request-Method": "GET"}
        r = self.cliente.options("/api/snapshot", headers=cabeceras)
        self.assertEqual(r.status_code, 200)
        self.assertEqual(r.headers.get("access-control-allow-origin"), "http://localhost:5173")
        r = self.cliente.options("/api/snapshot", headers={**cabeceras, "Access-Control-Request-Method": "POST"})
        self.assertEqual(r.status_code, 400)
        r = self.cliente.options("/api/snapshot", headers={**cabeceras, "Origin": "https://ejemplo.com"})
        self.assertEqual(r.status_code, 400)


class _RedisFalso:
    def __init__(self, datos):
        self.datos = dict(datos)

    async def get(self, clave):
        return self.datos.get(clave)

    async def set(self, clave, valor, ex=None):
        self.datos[clave] = valor


AHORA = datetime(2026, 12, 19, 4, 30, tzinfo=timezone.utc)


def _hace(minutos):
    return (AHORA - timedelta(minutes=minutos)).isoformat()


def _aviso(referencia="SENAMHI aviso 522", hasta=None):
    """Alerta de un aviso de SENAMHI como la guarda el snapshot (columnas de alerta_actual más oficial)."""
    return {"tipo": "aviso", "referencia": referencia, "zona": "Cajamarca", "nivel": "emergencia",
            "detalle": "Lluvias de nivel rojo", "valor": None, "umbral": None, "ventana_h": None, "ts": _hace(30),
            "lat": None, "lon": None, "hasta": hasta, "cobertura": 0.04, "en_capital": False, "desde": _hace(30),
            "oficial": True}


@unittest.skipUnless(HAY_FASTAPI, "fastapi y httpx no están instalados")
class TestRutas(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        from fastapi.testclient import TestClient
        config.ajustes.cache_clear()
        with mock.patch.dict("os.environ", {"SIMPAC_CORS_ORIGENES": ""}):
            cls.app = _importar_app()
        config.ajustes.cache_clear()
        cls.cliente = TestClient(cls.app.app)     # sin `with`: no corre el lifespan (ni abre Redis)
        # globales del backend.snapshot que usa esta app (el módulo puede no seguir en sys.modules)
        cls.snapshot = cls.app.salud_datos.__globals__

    def test_health_sigue_igual_y_no_lee_datos(self):
        falsa = mock.AsyncMock(side_effect=AssertionError("GET /health no lee el latido"))
        with mock.patch.object(self.app, "salud_datos", falsa):
            r = self.cliente.get("/health")
        self.assertEqual(r.status_code, 200)
        self.assertEqual(r.json(), {"ok": True, "service": "sifec-api"})
        falsa.assert_not_called()

    def test_health_datos(self):
        cuerpo = {"estado": "degradado", "generado_en": "2026-12-19T04:30:00+00:00",
                  "servicios": {"ingesta": {"ts": _hace(5), "caudal": None, "atrasado": False}},
                  "degradado_por": ["ana"]}
        with mock.patch.object(self.app, "salud_datos", mock.AsyncMock(return_value=cuerpo)):
            r = self.cliente.get("/health/datos", headers={"Origin": "http://localhost:8080"})
        self.assertEqual(r.status_code, 200)
        self.assertEqual(r.json(), cuerpo)
        self.assertEqual(r.headers.get("access-control-allow-origin"), "http://localhost:8080")

    def test_health_datos_con_supabase_caido_responde_200(self):
        async def sin_supabase(*a, **k):
            raise ConnectionError("sin red")

        with mock.patch.dict(self.snapshot, {"_leer": sin_supabase}), \
                mock.patch.dict(self.snapshot["_salud"], {"datos": None, "vence": 0.0}), \
                self.assertLogs("backend.snapshot", "WARNING"):
            r = self.cliente.get("/health/datos")
        self.assertEqual(r.status_code, 200)
        cuerpo = r.json()
        self.assertEqual(cuerpo["estado"], "degradado")
        self.assertIn("latido", cuerpo["error"])
        self.assertEqual(list(cuerpo["servicios"]), list(self.snapshot["SERVICIOS"]))

    def guardado(self, *alertas):
        """Snapshot como lo guarda el worker a las AHORA - 5 min, con todas las fuentes al día."""
        entrada = {"ok_en": _hace(5), "fallando_desde": None, "escritor": "sifec-worker@railway", "fallas": [],
                   "atrasado": False}
        fuentes = {s: {"ts": _hace(5), **entrada} for s in self.snapshot["SERVICIOS"]}
        fuentes["ingesta"]["caudal"] = 120
        fuentes["ana"]["caudal"] = None
        return {"generado": _hace(5), "indices": [], "enfen": None, "caudales": [], "alertas": list(alertas),
                "resumen": {"caudales": 0, "en_alerta": [], "nivel_bajo": [], "alertas": len(alertas),
                            "alertas_oficiales": len(alertas), "lluvia_sobre_referencia": 0},
                "fuentes": fuentes, "degradado": False, "degradado_por": [], "respaldo": False}

    def test_snapshot_trae_las_claves_nuevas_y_recalcula_las_fuentes(self):
        guardado = self.guardado(_aviso(hasta=_hace(-1440)))
        self.app.app.state.redis = _RedisFalso({"snapshot": json.dumps(guardado)})
        self.addCleanup(delattr, self.app.app.state, "redis")
        # tres horas después (worker detenido): el snapshot cacheado ya no dice que todo está al día
        with mock.patch.dict(self.snapshot, {"_ahora": lambda: AHORA + timedelta(hours=3)}):
            r = self.cliente.get("/api/snapshot")
        self.assertEqual(r.status_code, 200)
        cuerpo = r.json()
        self.assertEqual(list(cuerpo), list(guardado))
        self.assertEqual(cuerpo["alertas"], guardado["alertas"])
        self.assertIs(cuerpo["respaldo"], False)
        self.assertIs(cuerpo["degradado"], True)
        self.assertEqual(cuerpo["degradado_por"], ["ana", "avisos", "rios", "lluvia_nacional"])
        self.assertIs(cuerpo["fuentes"]["ingesta"]["atrasado"], True)

    def test_snapshot_con_supabase_caido_sirve_el_respaldo_sin_confirmar(self):
        httpx = self.snapshot["httpx"]

        async def sin_supabase():
            raise httpx.ConnectError("sin red")

        vigente, vencido = _aviso(hasta=_hace(-1440)), _aviso(referencia="SENAMHI aviso 518", hasta=_hace(-20))
        respaldo = json.dumps(self.guardado(vigente, vencido))
        self.app.app.state.redis = _RedisFalso({self.snapshot["CLAVE_RESPALDO"]: respaldo})
        self.addCleanup(delattr, self.app.app.state, "redis")
        # una hora después: los latidos guardados tienen 65 min, pero Supabase no responde y nada se confirmó
        with mock.patch.dict(self.snapshot, {"_armar": sin_supabase, "_ahora": lambda: AHORA + timedelta(hours=1)}), \
                self.assertLogs("backend.snapshot", "WARNING"):
            r = self.cliente.get("/api/snapshot")
        self.assertEqual(r.status_code, 200)
        cuerpo = r.json()
        self.assertEqual((cuerpo["respaldo"], cuerpo["degradado"]), (True, True))
        self.assertEqual(cuerpo["degradado_por"], ["ana", "avisos", "rios", "lluvia_nacional"])
        self.assertIs(cuerpo["fuentes"]["ingesta"]["atrasado"], False)   # lo último que se supo
        # el aviso que terminó hace 40 min no sale como de ahora
        self.assertEqual(cuerpo["alertas"], [vigente])
        self.assertEqual(cuerpo["resumen"]["alertas"], 1)


if __name__ == "__main__":
    unittest.main()
