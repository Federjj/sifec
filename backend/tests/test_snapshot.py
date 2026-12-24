"""
Snapshot de la API (backend/snapshot.py): de dónde salen las alertas (vista alerta_actual, o la
tabla alerta con la misma regla si falta la vista), la marca `oficial` de cada una y los conteos que
separan lo oficial de la lluvia medida; las fuentes (tabla latido) con `degradado`; la copia guardada
puesta al día al servirla (sin lo caducado; el respaldo con Supabase caído, degradado); y GET
/health/datos (salud_datos y su caché). Sin red, Redis ni httpx: se cargan con stubs y se simula la
lectura de Supabase (_leer).
"""
import asyncio
import importlib
import json
import re
import sys
import types
import unittest
from datetime import datetime, timedelta, timezone
from pathlib import Path
from unittest import mock

import backend
# Antes del patch.dict: lo que se importe por primera vez dentro de él sale de sys.modules al
# terminar, y otra prueba lo volvería a importar como un módulo distinto.
from backend import alerts, config  # noqa: F401


class _HTTPError(Exception):
    pass


class _HTTPStatusError(_HTTPError):
    def __init__(self, message, *, request=None, response=None):
        super().__init__(message)
        self.request, self.response = request, response


class _AsyncClient:
    def __init__(self, **kwargs):
        pass

    async def __aenter__(self):
        return self

    async def __aexit__(self, *exc):
        return False


def _importar_snapshot():
    """backend.snapshot con httpx y redis de mentira (fuera de esta prueba no quedan)."""
    httpx = types.ModuleType("httpx")
    httpx.AsyncClient, httpx.HTTPError, httpx.HTTPStatusError = _AsyncClient, _HTTPError, _HTTPStatusError
    redis, redis_asyncio = types.ModuleType("redis"), types.ModuleType("redis.asyncio")
    redis_asyncio.Redis, redis_asyncio.from_url = object, lambda *a, **k: None
    redis.asyncio = redis_asyncio
    previo = getattr(backend, "snapshot", None)
    with mock.patch.dict(sys.modules, {"httpx": httpx, "redis": redis, "redis.asyncio": redis_asyncio}):
        sys.modules.pop("backend.snapshot", None)
        modulo = importlib.import_module("backend.snapshot")
    if previo is not None:
        backend.snapshot = previo
    return modulo


snapshot = _importar_snapshot()

VISTA = "tipo,referencia,zona,nivel,detalle,valor,umbral,ventana_h,ts,lat,lon,hasta,cobertura,en_capital,desde"
VIEJAS = "tipo,referencia,zona,nivel,detalle,valor,umbral,ts"
AHORA = datetime(2026, 12, 19, 4, 30, tzinfo=timezone.utc)   # 23:30 del 18 en Lima
SERVICIOS = ("ingesta", "ana", "avisos", "rios", "lluvia_nacional", "hidrometria", "quebradas", "pronostico",
             "nowcast", "enfen", "titular", "push")
TODAS = ["ana", "avisos", "rios", "lluvia_nacional"]
CLAVES_SNAPSHOT = ["generado", "indices", "enfen", "caudales", "alertas", "resumen"]
SUPABASE = Path(__file__).resolve().parents[2] / "supabase"   # no está en la imagen del worker


def _iso(horas=0.0, minutos=0.0):
    """Hora ISO a `horas` (y `minutos`) de AHORA, como la devuelve PostgREST."""
    return (AHORA + timedelta(hours=horas, minutes=minutos)).isoformat()


TS = _iso(-1)
AVISO = {"tipo": "aviso", "referencia": "SENAMHI aviso 377", "zona": "Cajamarca", "nivel": "aviso",
         "detalle": "Lluvias en la sierra", "valor": None, "umbral": None, "ts": TS}
CAUDAL = {"tipo": "caudal", "referencia": "Chilete (Jequetepeque)", "zona": "Cajamarca", "nivel": "alerta",
          "detalle": "Caudal 80 m³/s, subiendo", "valor": 80.0, "umbral": 70.0, "ts": TS}
LLUVIA = {"tipo": "lluvia", "referencia": "CHOTA GORE@-6.55405,-78.67588", "zona": "Cajamarca", "nivel": "aviso",
          "detalle": "En Chota GORE (provincia de Chota) llovió 12.4 mm en la hora que terminó a las 18:00. ...",
          "valor": 12.4, "umbral": 10.0, "ts": TS}


def _de_la_vista(a, **extra):
    """Fila como la da alerta_actual: todas sus columnas (las que no se dan, null)."""
    return {**dict.fromkeys(VISTA.split(",")), **a, **extra}


def _fila(tipo, referencia, nivel="aviso", horas=-1.0, minutos=0.0, **extra):
    """Fila de la tabla alerta con las columnas de la vista; ts a `horas` (y `minutos`) de AHORA."""
    return _de_la_vista({"tipo": tipo, "referencia": referencia, "zona": "Cajamarca", "nivel": nivel,
                         "detalle": f"{tipo} {referencia}", "ts": _iso(horas, minutos)}, **extra)


async def _sin_supabase():
    """_armar con Supabase caído."""
    raise _HTTPError("Supabase no responde")


def _latido(servicio, hace_min=5, **resumen):
    return {"servicio": servicio, "ts": (AHORA - timedelta(minutes=hace_min)).isoformat(), "resumen": resumen}


def _al_dia(**cambios):
    """
    Latidos de todas las tareas menos el relevo, de hace 5 min y sin fallas; la ingesta con lecturas de
    ANA (caudal 120). `cambios` reemplaza la fila de un servicio (None = sin fila).
    """
    filas = {s: _latido(s, fallas=[], ok_en=_iso(minutos=-5), fallando_desde=None, escritor="sifec-worker@railway")
             for s in SERVICIOS if s != "ana"}
    filas["ingesta"]["resumen"]["caudal"] = 120
    filas.update(cambios)
    return [f for f in filas.values() if f is not None]


def _evaluar(filas, ahora=AHORA):
    return snapshot.evaluar_fuentes(snapshot._servicios(filas), ahora)


def _error(status):
    return _HTTPStatusError(f"error {status}", response=types.SimpleNamespace(status_code=status))


def _armar(alerta_actual=(), alerta=(), error_vista=None, error_tabla=None, latido=(), error_latido=None,
           ahora=AHORA):
    """
    Corre _armar con Supabase simulado -> (snapshot, lecturas [(tabla, select, filtros)]). La tabla alerta
    devuelve solo las columnas pedidas; con error_tabla falla el pedido de las columnas nuevas (una base sin
    las migraciones da 400).
    """
    leidas = []

    async def falso_leer(c, tabla, select, **filtros):
        leidas.append((tabla, select, filtros))
        if tabla == "alerta_actual":
            if error_vista:
                raise _error(error_vista)
            return [dict(a) for a in alerta_actual]
        if tabla == "alerta":
            if error_tabla and select == VISTA:
                raise _error(error_tabla)
            return [{k: a.get(k) for k in select.split(",") if k in a or select == VISTA} for a in alerta]
        if tabla == "latido":
            if error_latido:
                raise _error(error_latido)
            return [dict(f) for f in latido]
        return []

    with mock.patch.object(snapshot, "_leer", falso_leer):
        data = asyncio.run(snapshot._armar(ahora))
    return data, leidas


class TestAlertasDelSnapshot(unittest.TestCase):
    def test_lee_la_vista_y_marca_lo_oficial(self):
        hoy = {"hasta": _iso(0.5), "cobertura": 0.28, "en_capital": False, "desde": _iso(-23.5)}
        vista = [_de_la_vista(AVISO, **hoy), _de_la_vista(CAUDAL, lat=-7.2, lon=-78.9, en_capital=True),
                 _de_la_vista(LLUVIA, ventana_h=1, lat=-6.55405, lon=-78.67588)]
        data, leidas = _armar(alerta_actual=vista)
        # la vista ya deja fuera lo que no vale ahora: sin filtros, con las columnas de la regla del departamento
        [(select, filtros)] = [(s, f) for t, s, f in leidas if t == "alerta_actual"]
        self.assertEqual(select, VISTA)
        self.assertEqual(filtros, {"order": "ts.desc"})
        self.assertNotIn("alerta", [t for t, _, _ in leidas])
        # la lluvia medida nunca es oficial (la app y las push no la tratan como alerta)
        self.assertEqual([(a["tipo"], a["oficial"]) for a in data["alertas"]],
                         [("aviso", True), ("caudal", True), ("lluvia", False)])
        self.assertEqual(data["alertas"][2]["ventana_h"], 1)   # su umbral se lee con ventana_h
        # hasta, cobertura, en_capital y desde llegan tal cual (contrato 5: un aviso en parte del departamento)
        self.assertEqual({k: data["alertas"][0][k] for k in hoy}, hoy)
        self.assertIs(data["alertas"][1]["en_capital"], True)
        self.assertEqual(set(data["alertas"][0]), set(VISTA.split(",")) | {"oficial"})
        resumen = data["resumen"]
        self.assertEqual((resumen["alertas"], resumen["alertas_oficiales"], resumen["lluvia_sobre_referencia"]),
                         (3, 2, 1))

    def test_sin_alertas(self):
        data, _ = _armar()
        self.assertEqual(data["alertas"], [])
        self.assertEqual({k: data["resumen"][k] for k in ("alertas", "alertas_oficiales", "lluvia_sobre_referencia")},
                         {"alertas": 0, "alertas_oficiales": 0, "lluvia_sobre_referencia": 0})

    def test_sin_vista_lee_la_tabla_con_la_regla_de_la_vista(self):
        # sin alerta_actual (404) la tabla trae también los días que vienen y lo caducado: se filtra como la vista
        hoy = _fila("aviso", "SENAMHI aviso 522", "alerta", horas=-0.5, desde=_iso(-23.5), hasta=_iso(0.5),
                    cobertura=0.25, en_capital=False)
        manana = _fila("aviso", "SENAMHI aviso 522", "emergencia", horas=-0.5, desde=_iso(0.5), hasta=_iso(24.5),
                       cobertura=0.04, en_capital=False)
        terminado = _fila("aviso", "SENAMHI aviso 518", horas=-0.5, desde=_iso(-30), hasta=_iso(-1))
        termina_ahora = _fila("aviso", "SENAMHI lluvia 24h", horas=-0.5, desde=_iso(-24), hasta=_iso(0))
        empieza_ahora = _fila("aviso", "SENAMHI aviso 523", horas=-0.5, desde=_iso(0), hasta=_iso(10))
        # escrito hace 9 h (la tarea se detuvo) pero con su fin oficial después de ahora: vale hasta ese fin
        hidro = _fila("aviso_hidro", "SENAMHI hidro N.º 1935", "alerta", horas=-9, hasta=_iso(40), en_capital=True)
        caudal = _fila("caudal", "Chilete (Jequetepeque)", "alerta", horas=-1, valor=80.0, umbral=70.0,
                       lat=-7.2, lon=-78.9, en_capital=False)
        caudal_viejo = _fila("caudal", "Yonán (Jequetepeque)", "alerta", horas=-7.5)
        lluvia = _fila("lluvia", "CHOTA GORE@-6.55405,-78.67588", horas=-2, ventana_h=1, valor=12.4, umbral=10.0)
        lluvia_vieja = _fila("lluvia", "CUTERVO@-6.37,-78.82", horas=-3.5, ventana_h=6)
        lluvia_sin_ventana = _fila("lluvia", "SAN MARCOS", horas=-1)
        # los bordes de la vista: la lluvia vale 3 h justas desde su medición y lo que no tiene hasta, 7 h justas
        lluvia_3h = _fila("lluvia", "BAMBAMARCA@-6.68,-78.52", horas=-3, ventana_h=6)
        lluvia_3h_1min = _fila("lluvia", "CELENDIN@-6.87,-78.15", horas=-3, minutos=-1, ventana_h=1)
        caudal_7h = _fila("caudal", "Batán (Jequetepeque)", "alerta", horas=-7)
        bajo_7h_1min = _fila("nivel_bajo", "Ventanillas (Jequetepeque)", "alerta", horas=-7, minutos=-1)
        tabla = [hoy, manana, terminado, termina_ahora, empieza_ahora, hidro, caudal, caudal_viejo, lluvia,
                 lluvia_vieja, lluvia_sin_ventana, lluvia_3h, lluvia_3h_1min, caudal_7h, bajo_7h_1min]
        with self.assertLogs("backend.snapshot", "WARNING"):
            data, leidas = _armar(error_vista=404, alerta=tabla)
        [(select, filtros)] = [(s, f) for t, s, f in leidas if t == "alerta"]
        self.assertEqual(select, VISTA)
        self.assertEqual(filtros, {"vigente": "eq.true", "order": "ts.desc"})
        # el rojo de mañana no sale como de ahora; tampoco lo que ya terminó o caducó
        visibles = (hoy, empieza_ahora, hidro, caudal, lluvia, lluvia_3h, caudal_7h)
        self.assertEqual([(a["tipo"], a["referencia"], a["nivel"]) for a in data["alertas"]],
                         [(f["tipo"], f["referencia"], f["nivel"]) for f in visibles])
        self.assertEqual({k: data["alertas"][0][k] for k in ("desde", "hasta", "cobertura", "en_capital")},
                         {"desde": hoy["desde"], "hasta": hoy["hasta"], "cobertura": 0.25, "en_capital": False})
        self.assertTrue(all(set(a) == set(VISTA.split(",")) | {"oficial"} for a in data["alertas"]))
        self.assertEqual([a["oficial"] for a in data["alertas"]], [True, True, True, True, False, False, True])
        self.assertEqual((data["resumen"]["alertas_oficiales"], data["resumen"]["lluvia_sobre_referencia"]), (5, 2))

    @unittest.skipUnless(SUPABASE.is_dir(), "sin la carpeta supabase/")
    def test_regla_de_la_vista_igual_a_la_migracion(self):
        # _se_ve_ahora copia alerta_actual: la última migración que la define dice lo mismo (horas, bordes, columnas)
        definicion = re.compile(r"create (?:or replace )?view (?:public\.)?alerta_actual\b")
        con_vista = [m for m in sorted((SUPABASE / "migrations").glob("*.sql"))
                     if definicion.search(m.read_text(encoding="utf-8").lower())]
        self.assertTrue(con_vista)
        texto = con_vista[-1].read_text(encoding="utf-8").lower()
        sql = " ".join(texto[definicion.search(texto).end():].split(";", 1)[0].split())
        for clausula in ("select " + snapshot.COLUMNAS_ALERTA.replace(",", ", ") + " from public.alerta where vigente",
                         "and (desde is null or desde <= now())",
                         "when tipo = 'lluvia' then ventana_h is not null and ts >= now() - interval "
                         f"'{snapshot.LLUVIA_VALE_H} hours'",
                         "when hasta is not null then hasta > now()",
                         f"else ts >= now() - interval '{snapshot.SIN_HASTA_VALE_H} hours'"):
            with self.subTest(clausula):
                self.assertIn(clausula, sql)

    def test_base_sin_columnas_nuevas_lee_las_de_antes(self):
        # sin la vista ni las columnas (base anterior a las migraciones): las que faltan cuentan como null
        caudal_viejo = {**CAUDAL, "referencia": "Yonán (Jequetepeque)", "ts": _iso(-8)}
        with self.assertLogs("backend.snapshot", "WARNING") as registro:
            data, leidas = _armar(error_vista=404, error_tabla=400,
                                  alerta=[AVISO, CAUDAL, caudal_viejo, {**LLUVIA, "ventana_h": 1}])
        self.assertEqual(len(registro.records), 2)
        self.assertEqual([(s, f) for t, s, f in leidas if t == "alerta"],
                         [(VISTA, {"vigente": "eq.true", "order": "ts.desc"}),
                          (VIEJAS, {"vigente": "eq.true", "order": "ts.desc"})])
        # la lluvia sin ventana_h no se ve (como en la vista) y lo de más de 7 h tampoco
        self.assertEqual([a["referencia"] for a in data["alertas"]], [AVISO["referencia"], CAUDAL["referencia"]])
        self.assertEqual(set(data["alertas"][0]), set(VISTA.split(",")) | {"oficial"})   # mismas claves
        self.assertIsNone(data["alertas"][1]["desde"])
        self.assertEqual((data["resumen"]["alertas_oficiales"], data["resumen"]["lluvia_sobre_referencia"]), (2, 0))

    def test_otro_error_de_la_vista_no_se_tapa(self):
        # Supabase caído no es migración pendiente: el error sube y get_snapshot sirve el respaldo
        with self.assertRaises(_HTTPStatusError):
            _armar(error_vista=503)

    def test_otro_error_de_la_tabla_no_se_tapa(self):
        with self.assertLogs("backend.snapshot", "WARNING"), self.assertRaises(_HTTPStatusError):
            _armar(error_vista=404, error_tabla=503, alerta=[AVISO])

    def test_regla_de_la_vista_con_horas_que_no_se_entienden(self):
        ahora = AHORA
        self.assertFalse(snapshot._se_ve_ahora({"tipo": "aviso", "ts": TS, "desde": "mañana"}, ahora))
        self.assertFalse(snapshot._se_ve_ahora({"tipo": "aviso", "ts": TS, "hasta": "?"}, ahora))
        self.assertFalse(snapshot._se_ve_ahora({"tipo": "caudal", "ts": None}, ahora))
        # una hora sin zona se toma como UTC
        self.assertTrue(snapshot._se_ve_ahora({"tipo": "caudal", "ts": "2026-12-19T00:00:00"}, ahora))
        self.assertFalse(snapshot._se_ve_ahora({"tipo": "caudal", "ts": "2026-12-18T21:00:00"}, ahora))


class TestFuentes(unittest.TestCase):
    def test_todo_al_dia(self):
        data, leidas = _armar(latido=_al_dia())
        [(select, filtros)] = [(s, f) for t, s, f in leidas if t == "latido"]
        self.assertEqual(select, "servicio,ts,resumen")
        self.assertEqual(filtros, {"servicio": "in.(" + ",".join(SERVICIOS) + ")"})
        # claves nuevas al final: las de antes siguen iguales y en su lugar
        self.assertEqual(list(data), CLAVES_SNAPSHOT + ["fuentes", "degradado", "degradado_por", "respaldo"])
        self.assertIs(data["respaldo"], False)
        self.assertIs(data["degradado"], False)
        self.assertEqual(data["degradado_por"], [])
        self.assertEqual(list(data["fuentes"]), list(SERVICIOS))
        ingesta = data["fuentes"]["ingesta"]
        self.assertEqual(ingesta, {"ts": _iso(minutos=-5), "ok_en": _iso(minutos=-5), "fallando_desde": None,
                                   "escritor": "sifec-worker@railway", "fallas": [], "atrasado": False, "caudal": 120})
        self.assertEqual(set(data["fuentes"]["avisos"]),
                         {"ts", "ok_en", "fallando_desde", "escritor", "fallas", "atrasado", "via"})
        self.assertEqual([s for s in SERVICIOS if "via" in data["fuentes"][s]],
                         ["avisos", "rios", "hidrometria", "quebradas", "nowcast"])
        self.assertEqual(set(data["fuentes"]["lluvia_nacional"]),
                         {"ts", "ok_en", "fallando_desde", "escritor", "fallas", "atrasado"})
        # sin relevo de ANA (tarea opcional): atrasado y sin datos, pero ANA respondió por la ingesta
        self.assertEqual(data["fuentes"]["ana"], {"ts": None, "ok_en": None, "fallando_desde": None, "escritor": None,
                                                  "fallas": None, "atrasado": True, "caudal": None, "fuente": None,
                                                  "al_dia_en": None})
        json.dumps(data)   # se guarda en Redis como JSON

    def test_via_del_respaldo(self):
        # desde Railway la API y el visor de SENAMHI no dejan conectar (21-12-2026): leer por la GeoServer no es
        # una falla, y via lo dice; un worker anterior al respaldo no trae via
        filas = _al_dia(avisos=_latido("avisos", fallas=[], via="geoserver"),
                        rios=_latido("rios", fallas=["lista"], via=None),
                        hidrometria=_latido("hidrometria", fallas=[], via="api"),
                        quebradas=_latido("quebradas", fallas=[], via="geoserver"),
                        nowcast=_latido("nowcast", fallas=[], via="visor"))
        fuentes = _evaluar(filas)
        self.assertEqual({s: fuentes["servicios"][s]["via"] for s in snapshot.CON_VIA},
                         {"avisos": "geoserver", "rios": None, "hidrometria": "api", "quebradas": "geoserver",
                          "nowcast": "visor"})
        self.assertEqual(fuentes["degradado_por"], ["rios"])
        self.assertIsNone(_evaluar(_al_dia())["servicios"]["avisos"]["via"])
        raro = _al_dia(avisos=_latido("avisos", fallas=[], via=["geoserver"]))   # via que no es texto
        self.assertIsNone(_evaluar(raro)["servicios"]["avisos"]["via"])
        # una copia guardada del snapshot conserva via al volver a evaluarse
        self.assertEqual(snapshot.evaluar_fuentes(fuentes["servicios"], AHORA)["servicios"]["avisos"]["via"], "geoserver")

    def test_ana_por_la_ingesta_o_por_el_relevo(self):
        sin_ana = _latido("ingesta", fallas=["ana:2026-12-18"], caudal=None)   # Railway: ANA no le responde
        casos = [
            ("relevo al día", dict(ingesta=sin_ana, ana=_latido("ana", 30, caudal=85, fallas=[])), []),
            ("relevo con fallas", dict(ingesta=sin_ana, ana=_latido("ana", 30, caudal=85, fallas=["ana:2026-12-18"])),
             ["ana"]),
            ("relevo sin respuesta de ANA", dict(ingesta=sin_ana, ana=_latido("ana", 30, caudal=None, fallas=[])),
             ["ana"]),
            ("relevo de hace 119 min", dict(ingesta=sin_ana, ana=_latido("ana", 119, caudal=85, fallas=[])), []),
            ("relevo de hace 121 min", dict(ingesta=sin_ana, ana=_latido("ana", 121, caudal=85, fallas=[])), ["ana"]),
            # como relevo_ana.fresco: sin la lista de fallas no se sabe si ANA respondió entera
            ("relevo sin la lista fallas", dict(ingesta=sin_ana, ana=_latido("ana", 30, caudal=85)), ["ana"]),
            ("ingesta sin relevo", dict(ingesta=sin_ana), ["ana"]),
            ("ingesta con caudal 0", dict(ingesta=_latido("ingesta", 30, caudal=0, fallas=[])), []),
            ("ingesta con caudal y otra falla", dict(ingesta=_latido("ingesta", 30, caudal=40, fallas=["senamhi"])),
             []),
            ("ingesta de hace 121 min", dict(ingesta=_latido("ingesta", 121, caudal=120, fallas=[])), ["ana"]),
            ("ingesta de un worker viejo (sin caudal)", dict(ingesta=_latido("ingesta", 5, fallas=[])), ["ana"]),
            ("sin latido de la ingesta", dict(ingesta=None), ["ana"]),
        ]
        # el relevo comunitario: con la misma regla que el titular y la web (titular._motivo_ana, lib/salud.js
        # lectorSinAna), al día con fallas o sin ellas (una fecha que ningún teléfono mandó no es que ANA no
        # respondiera) y medido desde lo último que mandó un teléfono (al_dia_en), no desde la corrida
        def comunitario(hace_min, al_dia_min, **resumen):
            return _latido("ana", hace_min, fuente="comunidad",
                           al_dia_en=(AHORA - timedelta(minutes=al_dia_min)).isoformat(), **resumen)
        casos += [
            ("comunitario al día", dict(ingesta=sin_ana, ana=comunitario(10, 30, caudal=85, fallas=[])), []),
            ("comunitario con una fecha sin teléfonos",
             dict(ingesta=sin_ana, ana=comunitario(10, 30, caudal=85, fallas=["ana:2026-12-18"])), []),
            ("comunitario con lo último de los teléfonos de hace 121 min",
             dict(ingesta=sin_ana, ana=comunitario(10, 121, caudal=85, fallas=[])), ["ana"]),
            ("comunitario sin al_dia_en (un latido de antes)",
             dict(ingesta=sin_ana, ana=_latido("ana", 10, fuente="comunidad", caudal=85, fallas=["ana:2026-12-18"])), []),
            ("comunitario sin caudal", dict(ingesta=sin_ana, ana=comunitario(10, 30, caudal=None, fallas=[])), ["ana"]),
        ]
        for nombre, cambios, por in casos:
            with self.subTest(nombre):
                fuentes = _evaluar(_al_dia(**cambios))
                self.assertEqual(fuentes["degradado_por"], por)
                self.assertIs(fuentes["degradado"], bool(por))

    def test_listas_de_senamhi(self):
        casos = [
            ("un aviso sin polígonos no tumba la lista", dict(avisos=_latido("avisos", fallas=["aviso 377"])), []),
            ("tabla de avisos caída", dict(avisos=_latido("avisos", fallas=["tabla"])), ["avisos"]),
            ("tabla incompleta", dict(avisos=_latido("avisos", fallas=["tabla incompleta", "lluvia24h"])), ["avisos"]),
            ("un detalle hidrológico", dict(rios=_latido("rios", fallas=["detalle:70483"])), []),
            ("lista hidrológica rara", dict(rios=_latido("rios", fallas=["lista_rara"])), ["rios"]),
            ("migración pendiente", dict(rios=_latido("rios", fallas=["migracion"])), ["rios"]),
            ("fechas del visor de lluvia", dict(lluvia_nacional=_latido("lluvia_nacional", fallas=["fechas"])), []),
            ("capa de umbrales caída", dict(lluvia_nacional=_latido("lluvia_nacional", fallas=["umbrales"])),
             ["lluvia_nacional"]),
            ("avisos de hace 121 min", dict(avisos=_latido("avisos", 121, fallas=[])), ["avisos"]),
            ("lluvia de hace 119 min", dict(lluvia_nacional=_latido("lluvia_nacional", 119, fallas=[])), []),
            ("sin latido de rios", dict(rios=None), ["rios"]),
            ("fallas que no son lista (como en el titular)", dict(avisos=_latido("avisos", fallas="tabla")), []),
            ("todo caído, en orden", dict(ingesta=None, avisos=None, rios=None, lluvia_nacional=None), TODAS),
        ]
        for nombre, cambios, por in casos:
            with self.subTest(nombre):
                self.assertEqual(_evaluar(_al_dia(**cambios))["degradado_por"], por)

    def test_atrasado_por_servicio(self):
        # dos vueltas de una hora para las fuentes del semáforo (titular.LATIDO_VIEJO_H, contrato C2); tres
        # vueltas de su intervalo en el beat para las demás (como frontend/src/lib/salud.js)
        limites = {"ingesta": 120, "ana": 120, "avisos": 120, "rios": 120, "lluvia_nacional": 120,
                   "hidrometria": 180, "pronostico": 180, "titular": 90, "quebradas": 90, "nowcast": 15, "push": 15,
                   "enfen": 1080}
        self.assertEqual(snapshot.ATRASO_MIN, limites)
        for servicio, minutos in limites.items():
            with self.subTest(servicio):
                antes = _evaluar([_latido(servicio, minutos - 1, fallas=[])])["servicios"][servicio]
                despues = _evaluar([_latido(servicio, minutos + 1, fallas=[])])["servicios"][servicio]
                self.assertEqual((antes["atrasado"], despues["atrasado"]), (False, True))

    def test_limites_y_intervalos_del_beat(self):
        # si cambia un intervalo en backend/tareas.py, ATRASO_MIN tiene que acompañarlo
        try:
            from backend import tareas
            intervalos = {n: t.intervalo_s // 60 for n, t in tareas.TAREAS.items()}
        except (ImportError, AttributeError):
            self.skipTest("sin backend/tareas.py (o cambió su tabla)")
        semaforo = ("ingesta", "ana", "avisos", "rios", "lluvia_nacional")
        for servicio, limite in snapshot.ATRASO_MIN.items():
            with self.subTest(servicio):
                if servicio in semaforo:   # la ventana de 2 h del titular y de C2, al menos dos vueltas
                    self.assertEqual(limite, 120)
                    self.assertGreaterEqual(limite, 2 * intervalos[servicio])
                else:                      # tres vueltas, como la web
                    self.assertEqual(limite, 3 * intervalos[servicio])

    def test_las_demas_tareas_no_degradan(self):
        # el aviso de quebradas tampoco: no sube ni baja el semáforo
        filas = _al_dia(pronostico=_latido("pronostico", fallas=["pagina"]), hidrometria=_latido("hidrometria", 600),
                        push=None, titular=_latido("titular", 200), enfen=_latido("enfen", 2000, fallas=["informe"]),
                        quebradas=_latido("quebradas", 100, fallas=["atrasado"], via="geoserver"))
        fuentes = _evaluar(filas)
        self.assertEqual((fuentes["degradado"], fuentes["degradado_por"]), (False, []))
        self.assertEqual([s for s, e in fuentes["servicios"].items() if e["atrasado"]],
                         ["ana", "hidrometria", "quebradas", "enfen", "titular", "push"])
        self.assertEqual(fuentes["servicios"]["quebradas"]["fallas"], ["atrasado"])
        self.assertEqual(fuentes["servicios"]["pronostico"]["fallas"], ["pagina"])

    def test_sin_latido_las_fuentes_quedan_sin_confirmar(self):
        # el resto del snapshot se arma igual; nada se da por al día
        with self.assertLogs("backend.snapshot", "WARNING"):
            data, _ = _armar(alerta_actual=[_de_la_vista(AVISO)], error_latido=503)
        self.assertEqual(len(data["alertas"]), 1)
        self.assertIs(data["degradado"], True)
        self.assertEqual(data["degradado_por"], TODAS)
        self.assertTrue(all(e["ts"] is None and e["fallas"] is None and e["atrasado"]
                            for e in data["fuentes"].values()))

    def test_produccion_antes_del_despliegue(self):
        # latidos de producción del 19-12 04:24Z (código del 3 dic en Railway): sin ok_en, fallando_desde ni escritor
        filas = [_latido("avisos", 5, fallas=["tabla"], vigentes=None),
                 _latido("ingesta", 4, caudal=None, fallas=["ana:2026-12-17", "ana:2026-12-18"], lluvia=0),
                 _latido("rios", 6, fallas=["lista_rara"], filas=0),
                 _latido("lluvia_nacional", 5, fallas=[]),
                 _latido("pronostico", 5, fallas=["pagina"])]
        fuentes = _evaluar(filas)
        self.assertEqual(fuentes["degradado_por"], ["ana", "avisos", "rios"])
        self.assertEqual(fuentes["servicios"]["ingesta"]["escritor"], None)
        self.assertEqual(fuentes["servicios"]["ingesta"]["fallas"], ["ana:2026-12-17", "ana:2026-12-18"])


class TestMismaReglaQueElTitular(unittest.TestCase):
    """La API no importa código del worker: estas pruebas comparan sus constantes y su regla con las del worker."""

    def importar(self, nombre):
        try:
            return importlib.import_module(nombre)
        except Exception as e:   # el módulo del worker puede no estar o no importar aquí: no es de esta prueba
            self.skipTest(f"{nombre} no se pudo importar ({type(e).__name__})")

    def test_ventana_y_fallas_del_titular(self):
        titular = self.importar("backend.ingesta.titular")
        self.assertEqual(snapshot.ANA_RESPONDIO_MIN, titular.LATIDO_VIEJO_H * 60)
        for servicio in ("avisos", "rios", "lluvia_nacional"):
            self.assertEqual(snapshot.ATRASO_MIN[servicio], titular.LATIDO_VIEJO_H * 60)
        self.assertEqual(set(snapshot.FALLAS_CRITICAS["avisos"]), set(titular.FALLAS_AVISOS))
        self.assertEqual(set(snapshot.FALLAS_CRITICAS["rios"]), set(titular.FALLAS_HIDRO))
        self.assertEqual(set(snapshot.FALLAS_CRITICAS["lluvia_nacional"]), set(titular.FALLAS_LLUVIA))

    def test_relevo_como_relevo_ana_fresco(self):
        fresco = self.importar("backend.ingesta.relevo_ana").fresco
        ventana = timedelta(minutes=snapshot.ANA_RESPONDIO_MIN)
        sin_ana = _latido("ingesta", fallas=["ana:2026-12-18"], caudal=None)
        relevos = [_latido("ana", 30, caudal=85, fallas=[]), _latido("ana", 30, caudal=85, fallas=["ana:2026-12-18"]),
                   _latido("ana", 30, caudal=None, fallas=[]), _latido("ana", 30, caudal=85),
                   _latido("ana", 30, caudal=85, fallas="ana"), _latido("ana", 30, caudal=0, fallas=[]),
                   _latido("ana", 119, caudal=85, fallas=[]), _latido("ana", 120, caudal=85, fallas=[]),
                   _latido("ana", 121, caudal=85, fallas=[])]
        for fila in relevos:
            with self.subTest(ts=fila["ts"], resumen=fila["resumen"]):
                esperado = fresco(datetime.fromisoformat(fila["ts"]), fila["resumen"], AHORA, ventana)
                self.assertEqual("ana" not in _evaluar([sin_ana, fila])["degradado_por"], esperado)

    def test_regla_del_departamento_como_la_cuenta_el_docstring(self):
        # el docstring del módulo les dice a los clientes cómo usar en_capital y cobertura: esta tabla es esa regla,
        # y titular._nivel_efectivo, aplicado a las alertas del snapshot, tiene que dar lo mismo
        titular = self.importar("backend.ingesta.titular")
        doc = " ".join(snapshot.__doc__.split())
        for texto in ("_nivel_efectivo", "lluvia y nivel_bajo cuentan siempre como 'aviso'",
                      "un aviso, aviso_hidro o caudal en alerta o emergencia",
                      f"cobertura >= {titular.COBERTURA_ENTERA}", "si en_capital y cobertura son null"):
            self.assertIn(texto, doc)
        casos = [  # (tipo, nivel, en_capital, cobertura) -> nivel que cuenta en el departamento
            ("lluvia", "aviso", True, None, "aviso"),
            ("nivel_bajo", "emergencia", True, None, "aviso"),
            ("aviso", "emergencia", True, 0.04, "emergencia"),
            ("aviso", "emergencia", False, titular.COBERTURA_ENTERA, "emergencia"),
            ("aviso", "emergencia", False, 0.24, "aviso"),
            ("aviso", "emergencia", None, 0.1, "aviso"),
            ("aviso", "alerta", None, None, "alerta"),
            ("aviso", "aviso", False, 0.01, "aviso"),
            ("aviso_hidro", "emergencia", False, None, "aviso"),
            ("aviso_hidro", "alerta", True, None, "alerta"),
            ("aviso_hidro", "alerta", None, None, "alerta"),
            ("caudal", "emergencia", False, None, "aviso"),
            ("caudal", "emergencia", False, 0.9, "aviso"),   # la cobertura vale solo para el aviso de lluvias
            ("caudal", "alerta", True, None, "alerta"),
            ("caudal", "alerta", None, None, "alerta"),
        ]
        vista = [_de_la_vista({"tipo": t, "referencia": f"caso {i}", "zona": "Cajamarca", "nivel": n, "ts": TS},
                              ventana_h=1 if t == "lluvia" else None, en_capital=e, cobertura=c)
                 for i, (t, n, e, c, _) in enumerate(casos)]
        data, _ = _armar(alerta_actual=vista)
        self.assertEqual(len(data["alertas"]), len(casos))
        for alerta, caso in zip(data["alertas"], casos):
            with self.subTest(caso):
                self.assertEqual(titular._nivel_efectivo(alerta), caso[-1])


class _RedisFalso:
    def __init__(self, datos=None):
        self.datos, self.escrituras = dict(datos or {}), []

    async def get(self, clave):
        return self.datos.get(clave)

    async def set(self, clave, valor, ex=None):
        self.datos[clave] = valor
        self.escrituras.append((clave, ex))


class TestSnapshotServido(unittest.TestCase):
    def guardado(self):
        """Snapshot armado a las AHORA con todas las fuentes al día, como texto (lo que hay en Redis)."""
        data, _ = _armar(alerta_actual=[_de_la_vista(AVISO)], latido=_al_dia())
        self.assertIs(data["degradado"], False)
        return json.dumps(data, ensure_ascii=False)

    def servir(self, redis, ahora, armar=None):
        with mock.patch.object(snapshot, "_ahora", lambda: ahora):
            if armar is None:
                return asyncio.run(snapshot.get_snapshot(client=redis))
            with mock.patch.object(snapshot, "_armar", armar):
                return asyncio.run(snapshot.get_snapshot(client=redis))

    def test_el_cacheado_se_recalcula_con_la_hora_del_request(self):
        texto = self.guardado()
        redis = _RedisFalso({snapshot.CLAVE: texto})
        self.assertIs(self.servir(redis, AHORA + timedelta(minutes=10))["degradado"], False)
        servido = self.servir(redis, AHORA + timedelta(hours=3))
        self.assertIs(servido["degradado"], True)
        self.assertEqual(servido["degradado_por"], TODAS)
        self.assertIs(servido["fuentes"]["avisos"]["atrasado"], True)
        self.assertEqual(servido["fuentes"]["avisos"]["ts"], _iso(minutos=-5))   # el dato no cambia
        self.assertEqual(servido["alertas"], json.loads(texto)["alertas"])
        self.assertEqual(redis.escrituras, [])

    def test_el_respaldo_viejo_no_sale_como_al_dia(self):
        redis = _RedisFalso({snapshot.CLAVE_RESPALDO: self.guardado()})
        with self.assertLogs("backend.snapshot", "WARNING"):
            servido = self.servir(redis, AHORA + timedelta(hours=5), armar=_sin_supabase)
        self.assertIs(servido["degradado"], True)
        self.assertEqual(servido["degradado_por"], TODAS)
        self.assertEqual(redis.escrituras, [(snapshot.CLAVE, snapshot.RESPALDO_TTL)])

    def test_el_respaldo_reciente_tampoco_confirma_nada(self):
        # Supabase caído una hora después del último snapshot: sus latidos tienen menos de 2 h, pero ahora no se
        # pudo confirmar nada (lo mismo que dice GET /health/datos, que tampoco puede leer el latido)
        llamadas = []

        async def sin_supabase():
            llamadas.append(1)
            await _sin_supabase()

        redis = _RedisFalso({snapshot.CLAVE_RESPALDO: self.guardado()})
        una_hora = AHORA + timedelta(hours=1)
        with self.assertLogs("backend.snapshot", "WARNING"):
            servido = self.servir(redis, una_hora, armar=sin_supabase)
        self.assertIs(servido["respaldo"], True)
        self.assertEqual((servido["degradado"], servido["degradado_por"]), (True, TODAS))
        self.assertEqual(servido["generado"], AHORA.isoformat(timespec="seconds"))   # de cuándo es
        # fuentes queda con lo último que se supo
        self.assertEqual(servido["fuentes"]["avisos"]["ts"], _iso(minutos=-5))
        self.assertIs(servido["fuentes"]["avisos"]["atrasado"], False)
        self.assertEqual(servido["fuentes"]["ingesta"]["caudal"], 120)
        # la copia re-cacheada 60 s lleva la marca (el request siguiente tampoco sale al día); el respaldo, no
        self.assertIs(json.loads(redis.datos[snapshot.CLAVE])["respaldo"], True)
        self.assertIs(json.loads(redis.datos[snapshot.CLAVE_RESPALDO])["respaldo"], False)
        otra = self.servir(redis, una_hora + timedelta(seconds=30), armar=sin_supabase)
        self.assertEqual(len(llamadas), 1)   # salió de la copia re-cacheada
        self.assertEqual((otra["respaldo"], otra["degradado"], otra["degradado_por"]), (True, True, TODAS))

        async def latido_caido(*a, **k):
            raise _HTTPError("Supabase no responde")

        with mock.patch.dict(snapshot._salud, {"datos": None, "vence": 0.0}), \
                mock.patch.object(snapshot, "_leer", latido_caido), \
                mock.patch.object(snapshot, "_ahora", lambda: una_hora), \
                self.assertLogs("backend.snapshot", "WARNING"):
            salud = asyncio.run(snapshot.salud_datos())
        self.assertEqual((salud["estado"], salud["degradado_por"]), ("degradado", otra["degradado_por"]))

        # Supabase vuelve: el snapshot nuevo reemplaza las dos copias, sin la marca
        nuevo, _ = _armar(alerta_actual=[_de_la_vista(AVISO)], latido=_al_dia(), ahora=una_hora)

        async def con_supabase():
            return nuevo

        del redis.datos[snapshot.CLAVE]   # venció la copia de 60 s
        vuelto = self.servir(redis, una_hora + timedelta(minutes=2), armar=con_supabase)
        self.assertEqual((vuelto["respaldo"], vuelto["degradado"]), (False, False))
        self.assertIs(json.loads(redis.datos[snapshot.CLAVE])["respaldo"], False)

    def test_respaldo_de_una_version_anterior_tambien_sin_confirmar(self):
        viejo = {"generado": _iso(-0.1), "indices": [], "enfen": None, "caudales": [], "alertas": [],
                 "resumen": {"caudales": 0}}
        with self.assertLogs("backend.snapshot", "WARNING"):
            servido = self.servir(_RedisFalso({snapshot.CLAVE_RESPALDO: json.dumps(viejo)}), AHORA, armar=_sin_supabase)
        self.assertEqual((servido["respaldo"], servido["degradado"], servido["degradado_por"]), (True, True, TODAS))
        self.assertEqual(list(servido["fuentes"]), list(SERVICIOS))
        self.assertTrue(all(e["ts"] is None and e["atrasado"] for e in servido["fuentes"].values()))

    def test_lo_que_ya_caduco_no_se_sirve(self):
        # armado a las AHORA. Media hora después ya no valen el aviso que terminó, la lluvia medida hace más de 3 h
        # ni el caudal escrito hace más de 7 h: alerta_actual ya no los daría, y una copia guardada tampoco
        vence = _de_la_vista({**AVISO, "referencia": "SENAMHI aviso 522", "nivel": "emergencia"},
                             desde=_iso(-23.5), hasta=_iso(minutos=30), en_capital=True)
        sigue = _de_la_vista({**AVISO, "nivel": "alerta"}, desde=_iso(-3), hasta=_iso(5), cobertura=0.3)
        lluvia = _de_la_vista({**LLUVIA, "ts": _iso(-2.5)}, ventana_h=1)
        caudal_viejo = _de_la_vista({**CAUDAL, "referencia": "Yonán (Jequetepeque)", "ts": _iso(-6.5)})
        caudal = _de_la_vista(CAUDAL)   # escrito hace 1 h
        data, _ = _armar(alerta_actual=[vence, sigue, lluvia, caudal_viejo, caudal], latido=_al_dia())
        texto = json.dumps(data, ensure_ascii=False)
        conteos = ("alertas", "alertas_oficiales", "lluvia_sobre_referencia")
        self.assertEqual([data["resumen"][k] for k in conteos], [5, 4, 1])

        def referencias(s):
            return [a["referencia"] for a in s["alertas"]]

        # a los 29 min valen las cinco; a los 31, pasó el hasta del aviso y la lluvia y el caudal viejo caducaron
        self.assertEqual(referencias(self.servir(_RedisFalso({snapshot.CLAVE: texto}), AHORA + timedelta(minutes=29))),
                         referencias(data))
        servido = self.servir(_RedisFalso({snapshot.CLAVE: texto}), AHORA + timedelta(minutes=31))
        self.assertEqual(referencias(servido), [sigue["referencia"], caudal["referencia"]])
        self.assertEqual([servido["resumen"][k] for k in conteos], [2, 2, 0])
        self.assertEqual({k: servido["resumen"][k] for k in ("caudales", "en_alerta", "nivel_bajo")},
                         {k: data["resumen"][k] for k in ("caudales", "en_alerta", "nivel_bajo")})
        # el respaldo servido con Supabase caído tampoco trae el rojo que ya terminó
        with self.assertLogs("backend.snapshot", "WARNING"):
            respaldo = self.servir(_RedisFalso({snapshot.CLAVE_RESPALDO: texto}), AHORA + timedelta(minutes=31),
                                   armar=_sin_supabase)
        self.assertEqual(referencias(respaldo), [sigue["referencia"], caudal["referencia"]])
        self.assertEqual([respaldo["resumen"][k] for k in conteos], [2, 2, 0])

    def test_snapshot_de_una_version_anterior_se_sirve_tal_cual(self):
        # como lo dejó el código anterior: alertas sin hasta ni desde, sin fuentes; lo que todavía vale no cambia
        alerta = {**{k: AVISO.get(k) for k in VISTA.split(",")[:11]}, "ts": _iso(-0.5), "oficial": True}
        viejo = {"generado": _iso(-0.1), "indices": [], "enfen": None, "caudales": [], "alertas": [alerta],
                 "resumen": {"caudales": 0, "en_alerta": [], "nivel_bajo": [], "alertas": 1, "alertas_oficiales": 1,
                             "lluvia_sobre_referencia": 0}}
        self.assertEqual(self.servir(_RedisFalso({snapshot.CLAVE: json.dumps(viejo)}), AHORA), viejo)
        # un resumen sin los conteos no los gana
        sin_conteos = {**viejo, "alertas": [], "resumen": {"caudales": 0}}
        self.assertEqual(self.servir(_RedisFalso({snapshot.CLAVE: json.dumps(sin_conteos)}), AHORA), sin_conteos)

    def test_refresh_devuelve_degradado(self):
        async def falso_leer(c, tabla, select, **filtros):
            if tabla != "latido":
                return []
            return _al_dia(ingesta=_latido("ingesta", caudal=None, fallas=["ana:2026-12-18"]))

        redis = _RedisFalso()
        with mock.patch.object(snapshot, "_leer", falso_leer), mock.patch.object(snapshot, "_ahora", lambda: AHORA):
            corto = asyncio.run(snapshot.refresh_snapshot(client=redis))
        self.assertEqual((corto["degradado"], corto["degradado_por"]), (True, ["ana"]))
        self.assertEqual(json.loads(redis.datos[snapshot.CLAVE])["degradado_por"], ["ana"])
        self.assertEqual(redis.datos[snapshot.CLAVE], redis.datos[snapshot.CLAVE_RESPALDO])


class TestSaludDatos(unittest.TestCase):
    def setUp(self):
        self.reloj = [1000.0]
        self.pedidos = []
        self.filas = _al_dia()
        self.fallar = None
        for parche in (mock.patch.dict(snapshot._salud, {"datos": None, "vence": 0.0}),
                       mock.patch.object(snapshot, "_reloj", lambda: self.reloj[0]),
                       mock.patch.object(snapshot, "_ahora", lambda: AHORA),
                       mock.patch.object(snapshot, "_leer", self.falso_leer)):
            parche.start()
            self.addCleanup(parche.stop)

    async def falso_leer(self, c, tabla, select, **filtros):
        self.pedidos.append((tabla, select, filtros))
        await asyncio.sleep(0)   # otro request puede entrar mientras tanto
        if self.fallar:
            raise self.fallar
        return [dict(f) for f in self.filas]

    def salud(self):
        return asyncio.run(snapshot.salud_datos())

    def test_estado_ok(self):
        salud = self.salud()
        self.assertEqual(list(salud), ["estado", "generado_en", "servicios", "degradado_por"])
        self.assertEqual((salud["estado"], salud["generado_en"], salud["degradado_por"]),
                         ("ok", AHORA.isoformat(timespec="seconds"), []))
        self.assertEqual(list(salud["servicios"]), list(SERVICIOS))
        self.assertEqual(self.pedidos, [("latido", "servicio,ts,resumen",
                                         {"servicio": "in.(" + ",".join(SERVICIOS) + ")"})])

    def test_estado_degradado_con_la_misma_regla_del_snapshot(self):
        self.filas = _al_dia(ingesta=_latido("ingesta", caudal=None, fallas=["ana:2026-12-18"]),
                             rios=_latido("rios", fallas=["lista"]))
        salud = self.salud()
        self.assertEqual((salud["estado"], salud["degradado_por"]), ("degradado", ["ana", "rios"]))
        data, _ = _armar(latido=self.filas)
        self.assertEqual(salud["servicios"], data["fuentes"])

    def test_cache_de_60_segundos(self):
        self.assertEqual(snapshot.SALUD_TTL_S, 60)
        primera = self.salud()
        self.reloj[0] += 59
        self.assertIs(self.salud(), primera)
        self.assertEqual(len(self.pedidos), 1)
        self.reloj[0] += 1
        self.salud()
        self.assertEqual(len(self.pedidos), 2)

    def test_supabase_caido_responde_igual(self):
        self.fallar = _HTTPError("ConnectTimeout")
        with self.assertLogs("backend.snapshot", "WARNING"):
            salud = self.salud()
        self.assertEqual(salud["estado"], "degradado")
        self.assertEqual(salud["degradado_por"], TODAS)
        self.assertIn("latido", salud["error"])
        self.assertTrue(all(e["ts"] is None for e in salud["servicios"].values()))
        # la falla también se reusa: no se reintenta en cada request
        self.reloj[0] += 30
        self.assertIs(self.salud(), salud)
        self.assertEqual(len(self.pedidos), 1)

    def test_un_solo_pedido_con_requests_a_la_vez(self):
        async def varios():
            return await asyncio.gather(*(snapshot.salud_datos() for _ in range(5)))

        respuestas = asyncio.run(varios())
        self.assertEqual(len(self.pedidos), 1)
        self.assertTrue(all(r is respuestas[0] for r in respuestas))
        # otro event loop (asyncio.run nuevo) con el caché vencido: candado nuevo, sin error
        self.reloj[0] += 61
        asyncio.run(varios())
        self.assertEqual(len(self.pedidos), 2)


if __name__ == "__main__":
    unittest.main()
