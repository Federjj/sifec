"""
Avisos oficiales de SENAMHI: lista y detalle de la API, polígonos del WFS, textos oficiales,
íconos, lenguaje claro de las alertas y la regla de no borrar lo que no se pudo consultar. Sin
red ni psycopg. Muestras reales (backend/tests/muestras):
  - senamhi_api_avisos_lista_20261218.json: GET /api/risks/weather-warnings del 18-12-2026, los
    10 avisos emitidos y vigentes (del 516 al 528).
  - senamhi_api_aviso_29471_20261218.json y senamhi_api_aviso_29466_20261218.json: el detalle
    del 528 (LLUVIA EN LA SELVA) y del 523 (LLOVIZNA EN LA COSTA SUR), con 3 mapas cada uno.
  - senamhi_api_avisos_historial_20261218.json: 11 de los 518 avisos del histórico de 2026
    (finalizados, los 4 cancelados, actualizaciones y extensiones).
  - senamhi_api_avisos_historial_2025_20261218.json y senamhi_api_aviso_25462_20261218.json: los
    3 avisos de 2025 que terminaron en 2026 (467, 468 y 469) y el detalle del 469, que rigió el 1
    y el 2 de enero de 2026 (su WFS es qry:469_N_2025).
  - avisos_textos_20260922.json: los textos de los avisos 375 y 376 del 22-09-2026 (de la web
    anterior), con los que se fijaron las reglas del ícono y de la fecha de cada día.
Los GeoJSON del WFS son recortes armados como las respuestas reales (la GeoServer no cambió).
"""
import dataclasses
import json
import logging
import re
import unittest
import urllib.error
import urllib.parse
from contextlib import contextmanager
from copy import deepcopy
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
from unittest import mock

from backend.connectors import _http
from backend.connectors import senamhi_avisos as fuente
from backend.connectors.senamhi import HORA_PERU
from backend.ingesta import avisos as tarea
from backend.ingesta.guardar import SQL_LATIDO

UTC = timezone.utc
# 22-09-2026 a las 19:48 de Lima
AHORA = datetime(2026, 9, 23, 0, 48, tzinfo=UTC)
HOY = date(2026, 9, 22)   # fecha de Perú de AHORA
# 18-12-2026 a las 19:00 de Lima: el día de las muestras de la API
AHORA_DIC = datetime(2026, 12, 19, 0, 0, tzinfo=UTC)
HOY_DIC = date(2026, 12, 18)
RAIZ = Path(__file__).resolve().parents[2]
MUESTRAS = Path(__file__).parent / "muestras"
PAGINA = fuente.PAGINA_AVISO
TITULO_376 = "PRECIPITACIONES EN LA SIERRA NORTE Y COSTA NORTE"


def _muestra(nombre):
    return json.loads((MUESTRAS / nombre).read_bytes())


LISTA = _muestra("senamhi_api_avisos_lista_20261218.json")
DETALLE_528 = _muestra("senamhi_api_aviso_29471_20261218.json")
DETALLE_523 = _muestra("senamhi_api_aviso_29466_20261218.json")
HISTORIAL = _muestra("senamhi_api_avisos_historial_20261218.json")
HISTORIAL_2025 = _muestra("senamhi_api_avisos_historial_2025_20261218.json")
DETALLE_469 = _muestra("senamhi_api_aviso_25462_20261218.json")
TEXTOS = {(a["anio"], a["numero"]): fuente.TextoAviso(a["general"], {int(m): t for m, t in a["dias"].items()})
          for a in _muestra("avisos_textos_20260922.json")["avisos"]}
GENERAL_376, DIAS_376 = TEXTOS[(2026, 376)].general, TEXTOS[(2026, 376)].dias


def _con(respuesta, **items):
    """Copia de una respuesta de la lista con otros avisos: _con(LISTA, data=[...])."""
    return {**deepcopy(respuesta), **items}


def _sin_campo(detalle, campo):
    r = deepcopy(detalle)
    del r["data"]["weatherWarning"][campo]
    return r


def _movida(respuesta, dias):
    """Copia de una lista con las fechas de todos sus avisos corridas `dias` días (una respuesta vieja)."""
    r = deepcopy(respuesta)
    for x in r["data"]:
        for k in ("emissionDate", "startDate", "endDate"):
            x[k] = f"{fuente.fecha_hora_api(x[k]) + timedelta(days=dias):%d/%m/%Y %H:%M} horas"
    return r


def _error_http(url, codigo):
    error = urllib.error.HTTPError(url, codigo, "Error", {}, None)
    error.close()   # es un archivo: sin cerrarlo, avisa ResourceWarning al recolectarse
    return error


def _api(detalles=(DETALLE_528, DETALLE_523), lista=LISTA, wfs=None):
    """
    get_bytes simulado: la lista (o una página HTML si lista=None), los detalles dados (los demás
    responden 404) y el WFS (wfs(url) -> bytes). Devuelve la función y las URLs pedidas.
    """
    urls = []
    por_id = {d["data"]["weatherWarning"]["id"]: d for d in detalles}

    def falso(url, max_bytes=None):
        urls.append(url)
        if url == fuente.API_AVISOS:
            return b"<!doctype html><html>Mantenimiento</html>" if lista is None else json.dumps(lista).encode()
        if url.startswith(fuente.API_AVISOS + "/"):
            id_api = int(url.rsplit("/", 1)[1])
            if id_api in por_id:
                return json.dumps(por_id[id_api]).encode()
            raise _error_http(url, 404)
        if wfs and url.startswith(fuente.WFS_AVISO + "?"):
            return wfs(url)
        raise AssertionError(f"URL inesperada: {url}")
    return falso, urls


def _anillo(lon, lat, d=0.1):
    return [[[lon, lat], [lon + d, lat], [lon + d, lat + d], [lon, lat + d], [lon, lat]]]


def _feature(nivel, ini, fin, lon=-78.6, lat=-7.2, nro=376, mapa=1):
    return {"type": "Feature", "id": "view_aviso.fid-5ad84ba9_1a0cba83b22_-1bf9",
            "geometry": {"type": "MultiPolygon", "coordinates": [_anillo(lon, lat)]},
            "properties": {"gid": 25667, "nro_aviso": nro, "nro_mapa": mapa, "nivel": nivel,
                           "fecha_emi": "2026-09-21Z", "cod_fen": "1", "cod_even": "01",
                           "fech_ini": ini, "fech_fin": fin, "cod_sede": "00", "respons": "JMESIA",
                           "pub": 3, "cap": 0}}


def _fc(*features):
    return json.dumps({"type": "FeatureCollection", "totalFeatures": len(features),
                       "features": list(features), "crs": None}).encode()


WFS_376 = {
    1: _fc(_feature("Nivel 2", "2026-09-23T05:00:00Z", "2026-09-24T04:59:59Z"),
           _feature("Nivel 2", "2026-09-23T05:00:00Z", "2026-09-24T04:59:59Z", lon=-78.2, lat=-7.0)),
    2: _fc(_feature("Nivel 2", "2026-09-24T05:00:00Z", "2026-09-25T04:59:59Z", mapa=2)),
}
# El 374 trae su juego de septiembre y otro igual con fechas de agosto (registros erróneos).
WFS_374_1 = _fc(
    _feature("Nivel 3", "2026-09-20T05:00:00Z", "2026-09-21T04:59:59Z", nro=374),
    _feature("Nivel 2", "2026-09-20T05:00:00Z", "2026-09-21T04:59:59Z", nro=374),
    _feature("Nivel 2", "2026-08-20T05:00:00Z", "2026-08-21T04:59:59Z", nro=374),
    _feature("Nivel 3", "2026-08-20T05:00:00Z", "2026-08-21T04:59:59Z", nro=374),
)
EXCEPCION_XML = (b'<?xml version="1.0" ?><ServiceExceptionReport version="1.2.0"><ServiceException>'
                 b"java.lang.RuntimeException: Error</ServiceException></ServiceExceptionReport>")


def _wfs_528(url):
    """WFS simulado del 528 (del 19 al 21 de diciembre): un polígono de Nivel 2 por mapa."""
    mapa = int(_params(url)["viewparams"].split("_")[1])
    ini = datetime(2026, 12, 18, 5, tzinfo=UTC) + timedelta(days=mapa)
    fin = ini + timedelta(hours=23, minutes=59, seconds=59)
    return _fc(_feature("Nivel 2", f"{ini:%Y-%m-%dT%H:%M:%SZ}", f"{fin:%Y-%m-%dT%H:%M:%SZ}", nro=528, mapa=mapa))


def _feature_24h(nivel, fecha="2026-09-22Z", lon=-78.6):
    return {"type": "Feature", "geometry": {"type": "MultiPolygon", "coordinates": [_anillo(lon, -7.2)]},
            "properties": {"gid": 5, "nivel": nivel, "fecha": fecha,
                           "descripcio": "Ante el pronóstico de lluvias es probable la activación de quebradas...",
                           "recomendac": "Estar atentos a la información oficial...", "respons": "EROJAS"}}


def _liviana_24h(*fechas):
    """Respuesta de la vista de 24 h completa con propertyName=nivel,fecha (sin geometría)."""
    return _fc(*[{"type": "Feature", "id": f"view_aviso24h.fid-{i}", "geometry": None,
                  "properties": {"nivel": "Nivel 1" if i % 2 == 0 else "Nivel 2", "fecha": f}}
                 for i, f in enumerate(fechas)])


def _wfs_24h(filtrada, liviana=None):
    """get_bytes simulado: la consulta con cql_filter (sin Nivel 1) y la liviana (sin filtro)."""
    urls = []

    def falso(url, max_bytes=None):
        urls.append((url, max_bytes))
        return filtrada if "cql_filter" in _params(url) else liviana
    return falso, urls


def _aviso(numero=376, inicio=date(2026, 9, 23), fin=date(2026, 9, 24), titulo=None, id_api=None):
    """Un aviso como los de la lista. Sin id_api, areas_aviso no pide el detalle (un mapa por día)."""
    return fuente.Aviso(numero=numero, anio=2026, estado="emitido", emision=date(2026, 9, 21),
                        titulo=titulo or TITULO_376, inicio=inicio, fin=fin, nivel=2,
                        url=f"{PAGINA}{id_api or 28600 + numero}", id_api=id_api)


def _params(url):
    return dict(urllib.parse.parse_qsl(urllib.parse.urlparse(url).query))


def _lista_dic():
    return fuente.parse_lista(LISTA, HOY_DIC)


class _Corrida(unittest.TestCase):
    """Cada prueba es una corrida nueva: lo que el conector guardó de la API no pasa a otra."""

    def setUp(self):
        fuente.nueva_corrida()
        self.addCleanup(fuente.nueva_corrida)


class TestLista(_Corrida):
    def test_emitidos_y_vigentes_de_la_muestra(self):
        t = _lista_dic()
        self.assertEqual((t.filas, t.problemas), (10, []))
        self.assertEqual([a.numero for a in t.avisos], [528, 527, 526, 525, 524, 523, 522, 521, 517, 516])
        a = t.avisos[0]
        self.assertEqual((a.anio, a.estado, a.emision, a.inicio, a.fin, a.nivel),
                         (2026, "emitido", date(2026, 12, 17), date(2026, 12, 19), date(2026, 12, 21), 2))
        self.assertEqual(a.titulo, "LLUVIA EN LA SELVA")
        self.assertEqual((a.id_api, a.url),
                         (29471, "https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/avisos-meteorologicos/29471"))
        self.assertEqual((a.tema, a.mapas, a.cancelado, a.actualiza), ("lluvia", 3, False, None))
        por_numero = {x.numero: x for x in t.avisos}
        self.assertEqual((por_numero[523].estado, por_numero[523].nivel), ("vigente", 3))
        self.assertEqual([x.numero for x in t.avisos if x.nivel == 4], [526, 525, 522, 517, 516])
        self.assertEqual({x.numero: x.tema for x in t.avisos if x.tema != "temperatura"},
                         {528: "lluvia", 524: "viento", 523: "lluvia", 522: "lluvia"})
        self.assertEqual((por_numero[525].mapas, por_numero[521].mapas), (4, 3))   # del 19 al 22; del 16 al 18

    def test_vigencia_en_utc(self):
        a = _lista_dic().avisos[0]
        # del 19 a las 00:00 al 21 a las 23:59 de Lima
        self.assertEqual(a.inicio_utc, datetime(2026, 12, 19, 5, tzinfo=UTC))
        self.assertEqual(a.fin_utc, datetime(2026, 12, 22, 5, tzinfo=UTC))

    def test_fechas_de_la_api_en_hora_de_peru(self):
        f = fuente.fecha_hora_api("17/12/2026 16:53 horas")
        self.assertEqual(f, datetime(2026, 12, 17, 16, 53, tzinfo=HORA_PERU))
        self.assertEqual(f.astimezone(UTC), datetime(2026, 12, 17, 21, 53, tzinfo=UTC))
        self.assertEqual(fuente.fecha_hora_api("5/1/2027"), datetime(2027, 1, 5, tzinfo=HORA_PERU))
        self.assertEqual(fuente.fecha_hora_api(" 19/12/2026 10:00:00 hora "), datetime(2026, 12, 19, 10, tzinfo=HORA_PERU))
        for malo in ("2026-12-17", "31/02/2026 10:00 horas", "17/12/2026 25:00 horas",
                     "sábado, 19 de diciembre de 2026 a las 00:00 horas", "", None, 20261217):
            self.assertIsNone(fuente.fecha_hora_api(malo), malo)

    def test_respuesta_cambiada_no_es_sin_avisos(self):
        casos = [
            ("status False", {"status": False, "message": "Error interno", "trace": None, "data": None}),
            ("cambió de forma", {"estado": True, "datos": []}),
            ("cambió de forma", LISTA["data"]),   # sin el sobre {status, data}
            ("no es una lista", _con(LISTA, data={"items": LISTA["data"]})),
        ]
        for mensaje, respuesta in casos:
            with self.assertRaisesRegex(ValueError, mensaje):
                fuente.parse_lista(respuesta, HOY_DIC)
        # una página HTML en vez de JSON (mantenimiento, otra redirección): falla y no se reintenta
        falso, urls = _api(lista=None)
        with mock.patch.object(_http, "get_bytes", falso), self.assertRaisesRegex(ValueError, "no devolvió JSON"):
            fuente.tabla_avisos(HOY_DIC)
        self.assertEqual(urls, [fuente.API_AVISOS])

    def test_tabla_avisos_lee_la_lista_de_la_api(self):
        falso, urls = _api()
        with mock.patch.object(_http, "get_bytes", falso):
            t = fuente.tabla_avisos(HOY_DIC)
        self.assertEqual(urls, ["https://servicios.senamhi.gob.pe/api/risks/weather-warnings"])
        self.assertEqual(t, _lista_dic())

    def test_lista_vacia_no_es_sin_avisos(self):
        # en 2026 nunca hubo un día sin avisos: una lista vacía no autoriza a borrar lo guardado
        t = fuente.parse_lista(_con(LISTA, data=[]), HOY_DIC)
        self.assertEqual((t.avisos, t.filas), ([], 0))
        self.assertEqual(len(t.problemas), 1)
        self.assertIn("vino vacía", t.problemas[0])

    def test_lista_con_todos_los_avisos_terminados_no_es_sin_avisos(self):
        # Hallazgo: una lista no vacía sin ningún aviso sin terminar (todos 'Finalizado', o una
        # respuesta vieja de un caché) pasaba como entera y la tarea borraba todo lo guardado. En
        # 2025 y 2026 no hubo una sola hora sin algún aviso emitido o vigente.
        finalizados = _con(LISTA, data=[{**x, "status": "Finalizado"} for x in LISTA["data"]])
        t = fuente.parse_lista(finalizados, HOY_DIC)
        self.assertEqual((t.avisos, t.filas), ([], 10))
        self.assertEqual(t.problemas, ["la lista trae 10 avisos y todos ya terminaron (finalizados o con fin antes "
                                       "del 2026-12-18): no se lee como 'no hay avisos'"])
        # la misma lista de hace 6 días: sus avisos se leen, pero ninguno sigue
        t = fuente.parse_lista(_movida(LISTA, -6), HOY_DIC)
        self.assertEqual((len(t.avisos), len(t.problemas)), (10, 1))
        self.assertIn("todos ya terminaron", t.problemas[0])
        # la de hace 3 días tiene avisos que terminan hoy: está entera (la tarea descarta los demás)
        t = fuente.parse_lista(_movida(LISTA, -3), HOY_DIC)
        self.assertEqual(t.problemas, [])
        self.assertEqual([a.numero for a in t.avisos if a.fin >= HOY_DIC], [528, 527, 526, 525, 524])
        # un cancelado que no terminó cuenta: su cancelación tiene que borrar lo guardado
        cancelado = {**LISTA["data"][5], "status": "Cancelado", "cancelled": True}
        t = fuente.parse_lista(_con(LISTA, data=finalizados["data"] + [cancelado]), HOY_DIC)
        self.assertEqual(([(a.numero, a.cancelado) for a in t.avisos], t.problemas), ([(523, True)], []))

    def test_fechas_imposibles_son_problema(self):
        # Hallazgo: un "31/12/9999" de relleno pasaba como fin de un aviso y la tarea caía al
        # calcular su fin en UTC. En 2024-2026 emissionDate siempre es del año del aviso, el inicio
        # y el fin a lo sumo del siguiente, y ninguno dura más de 96 h.
        lista = deepcopy(LISTA)
        x528, x527, x526, x525, x524 = lista["data"][:5]
        x528["endDate"] = "31/12/9999 23:59 horas"
        x527["emissionDate"] = "01/01/0001 00:00 horas"
        x526["startDate"] = "19/12/2025 00:00 horas"   # año errado: rige más de un año
        x525["endDate"] = "28/12/2026 23:59 horas"     # 10 días
        del x524["title"]                              # sin título y con un fin de relleno pasado:
        x524["endDate"] = "01/01/0001 00:00 horas"     # no se da por terminado
        t = fuente.parse_lista(lista, HOY_DIC)
        self.assertEqual([a.numero for a in t.avisos], [523, 522, 521, 517, 516])
        self.assertEqual(t.problemas, [
            "aviso 528: fechas que no son de un aviso de 2026: emitido el 17/12/2026 16:53 horas, "
            "del 19/12/2026 00:00 horas al 31/12/9999 23:59 horas",
            "aviso 527: fechas que no son de un aviso de 2026: emitido el 01/01/0001 00:00 horas, "
            "del 19/12/2026 00:00 horas al 21/12/2026 23:59 horas",
            "aviso 526: dura más de 5 días: del 19/12/2025 00:00 horas al 22/12/2026 23:59 horas",
            "aviso 525: dura más de 5 días: del 19/12/2026 00:00 horas al 28/12/2026 23:59 horas",
            "aviso 524: sin title legible",
        ])

    def test_aviso_de_fin_de_anio(self):
        # El 469 de 2025 se emitió el 31-12-2025 y rigió el 1 y el 2 de enero de 2026: sigue siendo
        # de 2025 (los números se reinician cada año) y su WFS es qry:469_N_2025.
        vigentes = _con(HISTORIAL_2025, data=[{**x, "status": "Vigente"} for x in HISTORIAL_2025["data"]])
        t = fuente.parse_lista(vigentes, date(2026, 1, 1))
        self.assertEqual(([(a.anio, a.numero) for a in t.avisos], t.problemas),
                         ([(2025, 469), (2025, 468), (2025, 467)], []))
        a469 = t.avisos[0]
        self.assertEqual((a469.emision, a469.inicio, a469.fin, a469.mapas, a469.url),
                         (date(2025, 12, 31), date(2026, 1, 1), date(2026, 1, 2), 2, f"{PAGINA}25462"))
        self.assertEqual(a469.fin_utc, datetime(2026, 1, 3, 5, tzinfo=UTC))
        d = fuente.parse_detalle(DETALLE_469)
        self.assertEqual((d.id_api, d.numero, d.anio, [m.mapa for m in d.mapas]), (25462, 469, 2025, [1, 2]))
        falso, _ = _api(detalles=(DETALLE_469,))
        with mock.patch.object(_http, "get_bytes", falso):
            m = fuente.mapas_wfs(a469)
        self.assertEqual([(x, _params(u)["viewparams"], _params(u)["cql_filter"]) for x, u in m],
                         [(1, "qry:469_1_2025", "(cod_even<>13) AND nivel<>'Nivel 1'"),
                          (2, "qry:469_2_2025", "(cod_even<>13) AND nivel<>'Nivel 1'")])
        self.assertEqual(_params(fuente.url_wfs_armada(a469, 2))["viewparams"], "qry:469_2_2025")
        # los polígonos del 1 de enero son del 469 de 2025
        [area], descartados = fuente.areas_de_features(
            a469, 1, [_feature("Nivel 2", "2026-01-01T05:00:00Z", "2026-01-02T04:59:59Z", nro=469)])
        self.assertEqual((area.anio, area.numero, area.inicio, descartados),
                         (2025, 469, datetime(2026, 1, 1, 5, tzinfo=UTC), 0))

    def test_nivel_fuera_de_2_a_4_queda_sin_nivel(self):
        # El nivel de la lista es informativo (la tarea usa el de cada polígono del WFS): un
        # código raro o que falta deja nivel=None, sin problema.
        for code, nivel in ((2, 2), ("3", 3), (4, 4), (1, None), (5, None), (0, None), (None, None),
                            (True, None), (2.0, None), ("Fuerte", None)):
            item = deepcopy(LISTA["data"][0])
            item["level"]["code"] = code
            t = fuente.parse_lista(_con(LISTA, data=[item]), HOY_DIC)
            self.assertEqual(([a.nivel for a in t.avisos], t.problemas), ([nivel], []), code)
        sin_level = {k: v for k, v in LISTA["data"][0].items() if k != "level"}
        t = fuente.parse_lista(_con(LISTA, data=[sin_level]), HOY_DIC)
        self.assertEqual(([a.nivel for a in t.avisos], t.problemas), ([None], []))

    def test_aviso_repetido_se_lee_una_vez(self):
        # Antes se bajaba dos veces y salía dos veces en 'vigentes'.
        x528 = LISTA["data"][0]
        t = fuente.parse_lista(_con(LISTA, data=LISTA["data"] + [deepcopy(x528)]), HOY_DIC)
        self.assertEqual(([a.numero for a in t.avisos], t.filas, t.problemas),
                         ([528, 527, 526, 525, 524, 523, 522, 521, 517, 516], 11, []))
        # dos copias distintas del mismo aviso: se usa la primera y la lista no se da por entera
        otra = {**x528, "id": 29999, "title": "LLUVIA EN LA SELVA NORTE"}
        t = fuente.parse_lista(_con(LISTA, data=LISTA["data"] + [otra]), HOY_DIC)
        self.assertEqual([(a.numero, a.id_api, a.titulo) for a in t.avisos if a.numero == 528],
                         [(528, 29471, "LLUVIA EN LA SELVA")])
        self.assertEqual(t.problemas, ["aviso 528: repetido en la lista con otros datos (ids 29471 y 29999); "
                                       "se usa el primero"])

    def test_aviso_ilegible_no_tumba_los_demas(self):
        lista = deepcopy(LISTA)
        lista["data"][0]["startDate"] = "2026-12-19"            # 528: otro formato de fecha
        del lista["data"][1]["cancelled"]                         # 527: campo renombrado o quitado
        lista["data"][2]["year"] = "dos mil veintiséis"           # 526
        lista["data"][3]["endDate"] = "18/12/2026 23:59 horas"    # 525: termina antes de empezar
        lista["data"].append("basura")
        t = fuente.parse_lista(lista, HOY_DIC)
        self.assertEqual([a.numero for a in t.avisos], [524, 523, 522, 521, 517, 516])
        self.assertEqual(t.problemas, [
            "aviso 528: sin startDate legible",
            "aviso 527: sin cancelled legible",
            "aviso 526: sin year legible",
            "aviso 525: termina (18/12/2026 23:59 horas) antes de empezar (19/12/2026 00:00 horas)",
            "aviso #11 de la lista: no es un objeto: basura",
        ])
        # uno ilegible que ya terminó no importa
        lista["data"][0]["endDate"] = "17/12/2026 23:59 horas"
        self.assertNotIn("aviso 528: sin startDate legible", fuente.parse_lista(lista, HOY_DIC).problemas)

    def test_estado_desconocido_es_problema_si_el_aviso_sigue(self):
        lista = deepcopy(LISTA)
        for x in lista["data"]:
            if x["number"] in (528, 516):
                x["status"] = "Activo"
            elif x["number"] == 527:
                x["status"] = "Finalizado"   # aunque sus fechas digan otra cosa
        t = fuente.parse_lista(lista, HOY_DIC)
        self.assertEqual([a.numero for a in t.avisos], [526, 525, 524, 523, 522, 521, 517])
        self.assertEqual(t.problemas, ["aviso 528: estado desconocido 'Activo' y termina el 2026-12-21",
                                       "aviso 516: estado desconocido 'Activo' y termina el 2026-12-18"])
        # al día siguiente el 516 ya terminó: deja de ser problema
        t = fuente.parse_lista(lista, HOY_DIC + timedelta(days=1))
        self.assertEqual(t.problemas, ["aviso 528: estado desconocido 'Activo' y termina el 2026-12-21"])

    def test_cancelados_de_la_api(self):
        # el histórico: los finalizados se saltan y los cancelados (con su título de siempre) vienen
        # marcados; como todos ya terminaron, leído como lista no está entero
        t = fuente.parse_lista(HISTORIAL, HOY_DIC)
        self.assertEqual(t.filas, 11)
        self.assertEqual(t.problemas, ["la lista trae 11 avisos y todos ya terminaron (finalizados o con fin antes "
                                       "del 2026-12-18): no se lee como 'no hay avisos'"])
        self.assertEqual([(a.numero, a.cancelado, a.cancelado_api) for a in t.avisos],
                         [(455, True, True), (430, True, True), (425, True, True), (106, True, True)])
        self.assertEqual(t.avisos[0].titulo, "PRECIPITACIONES EN LA SIERRA SUR")
        # el 455 (del 6 al 8 de noviembre): 'emitido' si se canceló antes de empezar, si no 'vigente'
        [x455] = [x for x in HISTORIAL["data"] if x["number"] == 455]
        for hoy, estado in ((date(2026, 11, 5), "emitido"), (date(2026, 11, 7), "vigente")):
            [a] = fuente.parse_lista(_con(LISTA, data=[x455]), hoy).avisos
            self.assertEqual((a.estado, a.cancelado), (estado, True))
        # basta con status "Cancelado" o con cancelled
        for cambios in ({"status": "Cancelado", "cancelled": False}, {"status": "Vigente", "cancelled": True}):
            [a] = fuente.parse_lista(_con(LISTA, data=[{**LISTA["data"][5], **cambios}]), HOY_DIC).avisos
            self.assertTrue(a.cancelado, cambios)
        # y el título de la web vieja también lo dice
        self.assertTrue(_aviso(titulo="PRECIPITACIONES EN LA SIERRA (AVISO CANCELADO)").cancelado)
        self.assertFalse(_aviso().cancelado)

    def test_actualizacion_dice_a_que_aviso_reemplaza(self):
        casos = {
            (380, "PRECIPITACIONES EN LA SIERRA (ACTUALIZACIÓN DEL AVISO 373)"): (2026, 373),
            (93, "PRECIPITACIONES EN LA SIERRA (ACTUALIZACION DEL AVISO N° 090)"): (2026, 90),
            (2, "LLUVIA EN LA SELVA (ACTUALIZACIÓN DEL AVISO 380)"): (2025, 380),   # del año anterior
            (366, "INCREMENTO DE TEMPERATURA DIURNA EN LA COSTA Y SIERRA (EXTENSIÓN DEL AVISO 361)"): None,
            (376, "PRECIPITACIONES EN LA SIERRA NORTE Y COSTA NORTE"): None,
        }
        for (numero, titulo), esperado in casos.items():
            self.assertEqual(_aviso(numero, titulo=titulo).actualiza, esperado, titulo)
        # títulos reales de la API: las actualizaciones lo siguen diciendo en el título
        reales = {x["number"]: x["title"] for x in HISTORIAL["data"]}
        esperados = {519: (2026, 515), 426: (2026, 425), 280: (2026, 278), 184: (2026, 183), 179: (2026, 171),
                     518: None, 430: None, 520: None}   # 518 y 430 son extensiones
        for numero, esperado in esperados.items():
            self.assertEqual(_aviso(numero, titulo=reales[numero]).actualiza, esperado, reales[numero])

    def test_tema_desde_el_titulo(self):
        casos = {
            "PRECIPITACIONES EN LA SIERRA NORTE Y COSTA NORTE": "lluvia",
            "LLOVIZNA EN LA COSTA CENTRO Y SUR": "lluvia",
            "NEVADA EN LA SIERRA SUR": "lluvia",
            "LLUVIA EN LA SELVA-PRIMER FRIAJE (ACTUALIZACIÓN DEL AVISO 171)": "lluvia",
            "DÉCIMO FRIAJE EN LA SELVA": "temperatura",
            "DESCENSO DE TEMPERATURA NOCTURNA EN LA SIERRA": "temperatura",
            "INCREMENTO DE VIENTO EN LA COSTA": "viento",
            "OLEAJE ANÓMALO": "otro",
            # de la lista del 18-12-2026
            "PRECIPITACIONES EN LA COSTA NORTE Y CENTRO; Y SIERRA": "lluvia",
            "INCREMENTO DE TEMPERATURA NOCTURNA EN LA COSTA Y SIERRA": "temperatura",
            "INCREMENTO DE VIENTO EN LA SIERRA SUR": "viento",
        }
        for titulo, tema in casos.items():
            self.assertEqual(fuente.tema_de_titulo(titulo), tema, titulo)


class TestDetalle(_Corrida):
    def test_textos_y_mapas_del_528(self):
        d = fuente.parse_detalle(DETALLE_528)
        self.assertEqual((d.id_api, d.numero, d.anio), (29471, 528, 2026))
        self.assertEqual(d.texto.general,
                         "El SENAMHI informa que, desde el sábado 19 al lunes 21 de diciembre, se espera la ocurrencia "
                         "de lluvias, de ligera a fuerte intensidad en la selva. Esta lluvia estará acompañada de "
                         "descargas eléctricas y ráfagas de viento próximas a los 55 km/h.")
        self.assertEqual(sorted(d.texto.dias), [1, 2, 3])
        self.assertEqual(d.texto.dias[1], "El sábado 19 de diciembre prevén acumulados de lluvia entre 30 y 45 mm/día "
                                          "en la selva centro y entre 40 y 80 mm/día en la selva sur.")
        self.assertEqual([(m.mapa, m.cancelado) for m in d.mapas], [(1, False), (2, False), (3, False)])
        self.assertEqual(d.mapas[0].url_wfs,
                         "https://idesep.senamhi.gob.pe/geoserver/g_aviso/ows?service=WFS&version=1.0.0&request=GetFeature"
                         "&typeName=g_aviso:view_aviso&outputFormat=application/json&viewparams=qry:528_1_2026"
                         "&cql_filter=cod_even%3C%3E13")
        d523 = fuente.parse_detalle(DETALLE_523)
        self.assertEqual((d523.numero, sorted(d523.texto.dias)), (523, [1, 2, 3]))
        self.assertTrue(d523.texto.general.startswith("El SENAMHI informa que, del viernes 18 al domingo 20 de diciembre"))

    def test_departamentos_de_cada_mapa(self):
        # son del mapa entero (todos sus niveles), en mayúsculas y sin tildes, como vienen
        d = fuente.parse_detalle(DETALLE_528)
        self.assertEqual([m.departamentos for m in d.mapas], [
            ("AYACUCHO", "CUSCO", "JUNIN", "MADRE DE DIOS", "PASCO", "PUNO", "UCAYALI"),
            ("AMAZONAS", "CAJAMARCA", "HUANUCO", "LORETO", "PASCO", "SAN MARTIN", "UCAYALI"),
            ("AMAZONAS", "CAJAMARCA", "LORETO", "SAN MARTIN"),
        ])
        self.assertEqual({m.departamentos for m in fuente.parse_detalle(DETALLE_523).mapas},
                         {("AREQUIPA", "MOQUEGUA", "TACNA")})
        # sin la lista, vacía o sin nombres legibles: no se sabe (None); los repetidos y los espacios se limpian
        r = deepcopy(DETALLE_528)
        mapas = r["data"]["weatherWarning"]["maps"]
        del mapas[0]["departments"]
        mapas[1]["departments"] = [{"id": "06", "name": " CAJAMARCA "}, {"id": "06", "name": "CAJAMARCA"},
                                   {"id": "x", "name": None}, "LORETO", {"id": "13", "name": "LA  LIBERTAD"}]
        mapas[2]["departments"] = []
        self.assertEqual([m.departamentos for m in fuente.parse_detalle(r).mapas],
                         [None, ("CAJAMARCA", "LA LIBERTAD"), None])

    def test_espacios_html_y_largo_maximo(self):
        r = deepcopy(DETALLE_523)
        w = r["data"]["weatherWarning"]
        w["description"] = "El SENAMHI <b>informa</b>  que habrá llovizna &amp; neblina" + " en la costa sur" * 200
        w["maps"][1]["description"] = "El sábado 19  de diciembre\r\n se prevén " + "x " * 1000
        d = fuente.parse_detalle(r)
        self.assertTrue(d.texto.general.startswith("El SENAMHI informa que habrá llovizna & neblina en la costa sur"))
        self.assertEqual(len(d.texto.general), fuente.MAX_GENERAL)
        self.assertTrue(d.texto.dias[2].startswith("El sábado 19 de diciembre se prevén x x"))
        self.assertEqual(len(d.texto.dias[2]), fuente.MAX_TEXTO_DIA)

    def test_menor_y_mayor_sueltos_no_son_etiquetas(self):
        # Hallazgo: '<[^>]+>' borraba de "<20 mm/día" hasta ">40", y con eso los mm/día que lee
        # lectura_aviso. La API manda texto plano: solo se quitan etiquetas bien formadas.
        r = deepcopy(DETALLE_523)
        mapas = r["data"]["weatherWarning"]["maps"]
        literal = ("El viernes 18 de diciembre se esperan lluvias <20 mm/día en la selva norte y >40 mm/día "
                   "en la selva sur.")
        mapas[0]["description"] = literal
        mapas[1]["description"] = "<p>El sábado 19 de diciembre, acumulados &lt;5 mm/día<br/>en la costa sur.</p>"
        d = fuente.parse_detalle(r)
        self.assertEqual(d.texto.dias[1], literal)
        self.assertEqual(d.texto.dias[2], "El sábado 19 de diciembre, acumulados <5 mm/día en la costa sur.")

    def test_detalle_cambiado_es_falla(self):
        casos = [
            ("weatherWarning", _con(DETALLE_528, data={"aviso": DETALLE_528["data"]["weatherWarning"]})),
            ("id, number y year", _sin_campo(DETALLE_528, "number")),
            ("lista de mapas", _sin_campo(DETALLE_528, "maps")),
            ("status False", _con(DETALLE_528, status=False)),
            ("cambió de forma", DETALLE_528["data"]),
        ]
        for mensaje, respuesta in casos:
            with self.assertRaisesRegex(ValueError, mensaje):
                fuente.parse_detalle(respuesta)

    def test_mapas_sin_numero_repetidos_o_sin_texto(self):
        r = deepcopy(DETALLE_528)
        mapas = r["data"]["weatherWarning"]["maps"]
        mapas[0]["mapNumber"] = None
        mapas[1].update(description="   ", downloads=None)
        mapas[2]["mapNumber"] = 2   # repetido: gana el primero
        sin_general = r["data"]["weatherWarning"]
        sin_general["description"] = None
        d = fuente.parse_detalle(r)
        self.assertEqual([(m.mapa, m.url_wfs) for m in d.mapas], [(2, None)])
        self.assertEqual((d.texto.general, d.texto.dias), (None, {}))

    def test_textos_baja_la_lista_y_el_detalle_de_cada_aviso(self):
        falso, urls = _api()
        with mock.patch.object(_http, "get_bytes", falso), self.assertLogs(fuente.log, logging.WARNING) as logs:
            t = fuente.textos(f"{PAGINA}29466")   # el enlace del 523
        self.assertEqual(sorted(t), [(2026, 523), (2026, 528)])
        self.assertEqual(t[(2026, 523)].dias[3],
                         "El domingo 20 de diciembre se prevén acumulados de llovizna de 0.5 a 3 mm/día en Moquegua y Tacna.")
        self.assertEqual(t[(2026, 528)], fuente.parse_detalle(DETALLE_528).texto)
        # el detalle del enlace primero, luego la lista y un detalle por aviso; los que no están en
        # las muestras dan 404 (falla rápida: no cuenta para dejar de pedir detalles)
        self.assertEqual(urls, [f"{fuente.API_AVISOS}/29466", fuente.API_AVISOS] + [
            f"{fuente.API_AVISOS}/{i}" for i in (29471, 29470, 29469, 29468, 29467, 29465, 29464, 29448, 29447)])
        self.assertEqual(len(logs.records), 8)
        # además del log, una línea para el latido (sin ser falla)
        [nota] = fuente.parciales()
        self.assertTrue(nota.startswith("textos oficiales: 8 de 9 detalles de otros avisos no se leyeron (ids 29470, "
                                        "29469, 29468, 29467, 29465, 29464, 29448, 29447; el primero: HTTPError: "), nota)
        self.assertTrue(nota.endswith("); sus textos quedan para otra corrida"), nota)
        # la corrida siguiente empieza sin notas
        fuente.nueva_corrida()
        self.assertEqual(fuente.parciales(), [])

    def test_textos_sin_la_lista(self):
        falso, urls = _api(lista=None)
        with mock.patch.object(_http, "get_bytes", falso), self.assertLogs(fuente.log, logging.WARNING):
            t = fuente.textos(f"{PAGINA}29471")
        self.assertEqual(list(t), [(2026, 528)])
        self.assertEqual(urls, [f"{fuente.API_AVISOS}/29471", fuente.API_AVISOS])
        [nota] = fuente.parciales()
        self.assertTrue(nota.startswith("textos oficiales: sin la lista de avisos (ValueError: La API de SENAMHI no "
                                        "devolvió JSON"), nota)
        self.assertTrue(nota.endswith("; solo los del aviso 528"), nota)

    def test_textos_falla_si_falla_el_del_enlace(self):
        # Hallazgo: textos() solo fallaba si no se leía ningún detalle, así que una API de detalles
        # rota quedaba solo en el log. El del aviso enlazado es obligatorio: si falla, falla
        # textos() (la tarea anota "textos oficiales: ...") y no se pide nada más.
        falso, urls = _api(detalles=(DETALLE_523,))   # el detalle del 528 da 404
        with mock.patch.object(_http, "get_bytes", falso), self.assertRaises(urllib.error.HTTPError):
            fuente.textos(f"{PAGINA}29471")
        self.assertEqual(urls, [f"{fuente.API_AVISOS}/29471"])
        # el del enlace cambió de forma: también
        fuente.nueva_corrida()
        falso, urls = _api(detalles=(_sin_campo(DETALLE_528, "maps"), DETALLE_523))
        with mock.patch.object(_http, "get_bytes", falso), self.assertRaisesRegex(ValueError, "lista de mapas"):
            fuente.textos(f"{PAGINA}29471")
        # los demás son opcionales: el del enlace basta
        fuente.nueva_corrida()
        falso, _ = _api(detalles=(DETALLE_528,))
        with mock.patch.object(_http, "get_bytes", falso), self.assertLogs(fuente.log, logging.WARNING) as logs:
            self.assertEqual(list(fuente.textos(f"{PAGINA}29471")), [(2026, 528)])
        self.assertEqual(len(logs.records), 9)

    def test_un_detalle_por_corrida(self):
        # Hallazgo: textos() y mapas_wfs() pedían el mismo detalle (cada uno con sus reintentos) en
        # cada corrida, y textos() otra vez la lista. Lo bajado se guarda CACHE_API_S y
        # tabla_avisos, con la que empieza cada corrida, lo olvida.
        falso, urls = _api(wfs=_wfs_528)
        reloj = [1000.0]
        with mock.patch.object(_http, "get_bytes", falso), mock.patch.object(fuente, "_reloj", lambda: reloj[0]), \
                self.assertLogs(fuente.log, logging.WARNING):
            a528 = fuente.tabla_avisos(HOY_DIC).avisos[0]
            fuente.textos(a528.url)
            areas, _ = fuente.areas_aviso(a528)
            self.assertEqual(len(areas), 3)
            self.assertEqual((urls.count(fuente.API_AVISOS), urls.count(f"{fuente.API_AVISOS}/29471")), (1, 1))
            # pasado CACHE_API_S se vuelve a pedir
            reloj[0] += fuente.CACHE_API_S
            fuente.mapas_wfs(a528)
            self.assertEqual(urls.count(f"{fuente.API_AVISOS}/29471"), 2)
            # y la corrida siguiente empieza de cero
            fuente.tabla_avisos(HOY_DIC)
            fuente.mapas_wfs(a528)
            self.assertEqual((urls.count(fuente.API_AVISOS), urls.count(f"{fuente.API_AVISOS}/29471")), (2, 3))

    def test_api_colgada_deja_de_pedir_detalles(self):
        # Hallazgo: con los detalles colgados cada uno costaba hasta ~96 s (3 intentos de 30 s) en
        # textos() y otra vez en mapas_wfs(): ~20 peticiones, más de media hora de corrida. Tras
        # MAX_FALLAS_DETALLE fallas de red en la corrida, los que faltan no se piden.
        avisos = _lista_dic().avisos
        for caso, error in (("timeout", lambda url: TimeoutError("timed out")),
                            ("503", lambda url: _error_http(url, 503))):
            pedidas = []

            def falso(url, max_bytes=None, error=error):
                pedidas.append(url)
                if url == fuente.API_AVISOS:
                    return json.dumps(LISTA).encode()
                raise error(url)

            with mock.patch.object(_http, "get_bytes", falso), mock.patch.object(_http.time, "sleep") as espera, \
                    self.assertLogs(level=logging.WARNING) as logs:
                fuente.tabla_avisos(HOY_DIC)
                with self.assertRaises(OSError, msg=caso):
                    fuente.textos(avisos[0].url)        # el del enlace (528): 3 intentos, falla
                fuente.mapas_wfs(avisos[1])             # el 527: 3 intentos, se arma
                m = fuente.mapas_wfs(avisos[2])         # el 526: ya no se pide
            self.assertEqual(pedidas, [fuente.API_AVISOS] + [f"{fuente.API_AVISOS}/29471"] * 3
                             + [f"{fuente.API_AVISOS}/29470"] * 3, caso)
            self.assertEqual([c.args for c in espera.call_args_list], [(2,), (4,)] * 2, caso)
            self.assertEqual(m, [(k, fuente.url_wfs_armada(avisos[2], k)) for k in (1, 2, 3, 4)], caso)
            self.assertTrue(any("no se pide el detalle del aviso con id 29469: la API ya tuvo 2 fallas de red"
                                in x for x in logs.output), caso)
        # la corrida siguiente los vuelve a pedir
        falso, urls = _api()
        with mock.patch.object(_http, "get_bytes", falso):
            fuente.tabla_avisos(HOY_DIC)
            self.assertEqual(fuente.detalle(29471), fuente.parse_detalle(DETALLE_528))
        self.assertEqual(urls, [fuente.API_AVISOS, f"{fuente.API_AVISOS}/29471"])

    def test_textos_solo_de_avisos_del_observatorio(self):
        for url in ("https://otro.example/gestion-riesgo-desastres/avisos-meteorologicos/29471",
                    "http://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/avisos-meteorologicos/29471",
                    "https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/avisos-hidrologicos/71162",
                    "https://www.senamhi.gob.pe/?p=aviso-meteorologico-vigente&a=2026&b=28968&c=00&d=SENA", None):
            with self.assertRaisesRegex(ValueError, "fuera de observatorio.senamhi.gob.pe"):
                fuente.textos(url)
        self.assertEqual((fuente.id_de_url(f"{PAGINA}29471"), fuente.id_de_url(f"{PAGINA}29471/")), (29471, 29471))

    def test_atribucion_literal(self):
        self.assertTrue(fuente.ATRIBUCION.startswith("Información recopilada y trabajada por el Servicio "
                                                     "Nacional de Meteorología e Hidrología del Perú."))
        self.assertTrue(fuente.ATRIBUCION.endswith("es de mi (nuestra) entera responsabilidad"))


class TestPoligonos(_Corrida):
    def test_duplicados_con_fechas_erroneas_se_descartan(self):
        aviso = _aviso(374, date(2026, 9, 20), date(2026, 9, 22), "LLOVIZNA EN LA COSTA CENTRO Y SUR")
        areas, descartados = fuente.areas_de_features(aviso, 1, json.loads(WFS_374_1)["features"])
        self.assertEqual(descartados, 2)
        self.assertEqual(sorted((a.mapa, a.nivel, len(a.geometrias)) for a in areas), [(1, 2, 1), (1, 3, 1)])
        self.assertEqual({a.inicio for a in areas}, {datetime(2026, 9, 20, 5, tzinfo=UTC)})

    def test_mapas_del_detalle_con_la_url_de_la_api_sin_nivel_1(self):
        # La URL de downloads.geojson filtra cod_even<>13 y deja el Nivel 1 (2,3 MB en vez de 88 kB
        # en el mapa 1 del 528): se pide la misma, sin el Nivel 1.
        falso, urls = _api(wfs=_wfs_528)
        with mock.patch.object(_http, "get_bytes", falso):
            areas, descartados = fuente.areas_aviso(_lista_dic().avisos[0])
        self.assertEqual(urls[0], f"{fuente.API_AVISOS}/29471")
        self.assertEqual(len(urls), 4)   # el detalle y un WFS por mapa
        for mapa, url in enumerate(urls[1:], 1):
            self.assertTrue(url.startswith("https://idesep.senamhi.gob.pe/geoserver/g_aviso/ows?"))
            p = _params(url)
            self.assertEqual((p["request"], p["typeName"], p["viewparams"], p["cql_filter"], p["outputFormat"]),
                             ("GetFeature", "g_aviso:view_aviso", f"qry:528_{mapa}_2026",
                              "(cod_even<>13) AND nivel<>'Nivel 1'", "application/json"))
        self.assertEqual(descartados, 0)
        self.assertEqual([(a.tipo, a.numero, a.mapa, a.nivel, a.inicio) for a in areas],
                         [("meteorologico", 528, m, 2, datetime(2026, 12, 18 + m, 5, tzinfo=UTC)) for m in (1, 2, 3)])
        # cada área lleva los departamentos que el detalle nombra en su mapa
        self.assertEqual([a.departamentos_api for a in areas],
                         [m.departamentos for m in fuente.parse_detalle(DETALLE_528).mapas])
        self.assertEqual(fuente.parciales(), [])

    def test_url_de_la_api_ajena_no_se_pide(self):
        a = _lista_dic().avisos[0]   # 528
        buena = DETALLE_528["data"]["weatherWarning"]["maps"][0]["downloads"]["geojson"]
        self.assertIsNotNone(fuente.url_wfs_de_api(a, 1, buena))
        malas = {
            "otro host": buena.replace("idesep.senamhi.gob.pe", "idesep.example.com"),
            "sin https": buena.replace("https://", "http://"),
            "otro mapa": buena.replace("qry:528_1_2026", "qry:528_2_2026"),
            "otro año": buena.replace("qry:528_1_2026", "qry:528_1_2025"),
            "otra capa": buena.replace("g_aviso:view_aviso", "g_aviso:otra_vista"),
            "otra ruta": buena.replace("/g_aviso/ows", "/g_otro/ows"),
            "otra petición": buena.replace("GetFeature", "DescribeFeatureType"),
            "vacía": "",
        }
        for caso, url in malas.items():
            self.assertIsNone(fuente.url_wfs_de_api(a, 1, url), caso)
        # sin cql_filter queda solo el del Nivel 1; en otro formato, se pide igual en GeoJSON
        sin_filtro = buena.replace("&cql_filter=cod_even%3C%3E13", "").replace("application/json", "KML")
        p = _params(fuente.url_wfs_de_api(a, 1, sin_filtro))
        self.assertEqual((p["cql_filter"], p["outputFormat"]), ("nivel<>'Nivel 1'", "application/json"))
        # si la URL del detalle no sirve (o no vino), ese mapa se arma
        r = deepcopy(DETALLE_528)
        mapas = r["data"]["weatherWarning"]["maps"]
        mapas[1]["downloads"]["geojson"] = malas["otro host"]
        del mapas[2]["downloads"]
        falso, _ = _api(detalles=(r,))
        with mock.patch.object(_http, "get_bytes", falso):
            m = fuente.mapas_wfs(a)
        self.assertEqual([x for x, _ in m], [1, 2, 3])
        self.assertIn("cod_even<>13", _params(m[0][1])["cql_filter"])
        self.assertEqual(m[1:], [(2, fuente.url_wfs_armada(a, 2)), (3, fuente.url_wfs_armada(a, 3))])

    def test_de_la_url_de_la_api_solo_se_toma_el_filtro(self):
        # Hallazgo: de downloads.geojson se copiaban todos los parámetros: un srsName, maxFeatures o
        # version que SENAMHI agregara a su enlace cambiaba en silencio los polígonos guardados.
        a = _lista_dic().avisos[0]   # 528
        buena = DETALLE_528["data"]["weatherWarning"]["maps"][0]["downloads"]["geojson"]
        esperada = {"service": "WFS", "version": "1.0.0", "request": "GetFeature", "typeName": "g_aviso:view_aviso",
                    "viewparams": "qry:528_1_2026", "cql_filter": "(cod_even<>13) AND nivel<>'Nivel 1'",
                    "outputFormat": "application/json"}
        limpia = fuente.url_wfs_de_api(a, 1, buena)
        self.assertEqual(_params(limpia), esperada)
        self.assertEqual(len(urllib.parse.parse_qsl(urllib.parse.urlparse(limpia).query)), len(esperada))
        for extra in ("srsName=EPSG:3857", "maxFeatures=1", "count=1", "bbox=-80,-10,-70,0", "propertyName=nivel",
                      "sortBy=nivel", "version=2.0.0", "VERSION=1.1.0", "startIndex=5", "resultType=hits",
                      "outputFormat=KML", "format_options=callback:x"):
            self.assertEqual(fuente.url_wfs_de_api(a, 1, f"{buena}&{extra}"), limpia, extra)
        # GeoServer no distingue mayúsculas en los nombres de los parámetros
        mayusculas = buena
        for nombre in ("request", "typeName", "viewparams", "cql_filter", "service"):
            mayusculas = mayusculas.replace(f"{nombre}=", f"{nombre.upper()}=")
        self.assertEqual(_params(fuente.url_wfs_de_api(a, 1, mayusculas)), esperada)
        # filtros que no son comparaciones simples unidas con AND: se arma la URL (sin el de la API)
        for filtro in ("cod_even<>13 OR 1=1", "(cod_even<>13)", "cod_even<>13) OR (1=1", "INCLUDE",
                       "strToLowerCase(nivel)<>'nivel 1'", "nivel<>'Nivel 1'' OR ''a'='a'", "cod_even<>13;"):
            url = buena.replace("cod_even%3C%3E13", urllib.parse.quote(filtro, safe=""))
            self.assertIsNone(fuente.url_wfs_de_api(a, 1, url), filtro)
        for filtro in ("cod_even<>13 AND pub=3", "cod_even <> '13'", "nivel<>'Nivel 1' and cap=0"):
            url = buena.replace("cod_even%3C%3E13", urllib.parse.quote(filtro, safe=""))
            self.assertEqual(_params(fuente.url_wfs_de_api(a, 1, url))["cql_filter"],
                             f"({filtro}) AND nivel<>'Nivel 1'", filtro)
        # un parámetro de los que se leen, repetido (no se sabe cuál usaría GeoServer), u otro servicio
        for extra in ("viewparams=qry:528_1_2026", "cql_filter=INCLUDE", "CQL_FILTER=cod_even<>13",
                      "typeName=g_aviso:view_aviso", "service=WFS", "Request=GetFeature"):
            self.assertIsNone(fuente.url_wfs_de_api(a, 1, f"{buena}&{extra}"), extra)
        self.assertIsNone(fuente.url_wfs_de_api(a, 1, buena.replace("service=WFS", "service=WMS")))

    def test_sin_detalle_se_pide_un_mapa_por_dia(self):
        a526 = _lista_dic().avisos[2]   # del 19 al 22: 4 mapas
        falso, urls = _api(detalles=())   # el detalle da 404
        with mock.patch.object(_http, "get_bytes", falso), self.assertLogs(fuente.log, logging.WARNING) as logs:
            m = fuente.mapas_wfs(a526)
        self.assertEqual(m, [(k, fuente.url_wfs_armada(a526, k)) for k in (1, 2, 3, 4)])
        self.assertIn("HTTPError", logs.output[0])
        self.assertEqual(_params(m[0][1])["cql_filter"], "nivel<>'Nivel 1'")
        # va también al latido (sin ser falla); sin el detalle, las áreas no traen los departamentos de la API
        self.assertEqual(fuente.parciales(), ["aviso 526: sin el detalle de la API (HTTPError: HTTP Error 404: Error); "
                                              "se pidió un mapa por día de vigencia y sus departamentos salen de las "
                                              "estaciones"])

        def wfs(url):
            mapa = int(_params(url)["viewparams"].split("_")[1])
            ini = datetime(2026, 12, 18, 5, tzinfo=UTC) + timedelta(days=mapa)
            return _fc(_feature("Nivel 2", f"{ini:%Y-%m-%dT%H:%M:%SZ}", f"{ini + timedelta(hours=23):%Y-%m-%dT%H:%M:%SZ}",
                                nro=526, mapa=mapa))

        falso, _ = _api(detalles=(), wfs=wfs)
        with mock.patch.object(_http, "get_bytes", falso), self.assertLogs(fuente.log, logging.WARNING):
            areas, _ = fuente.areas_aviso(a526)
        self.assertEqual([(a.mapa, a.departamentos_api) for a in areas], [(k, None) for k in (1, 2, 3, 4)])
        # el detalle de otro aviso tampoco sirve
        falso, _ = _api()
        with mock.patch.object(_http, "get_bytes", falso), self.assertLogs(fuente.log, logging.WARNING) as logs:
            m = fuente.mapas_wfs(dataclasses.replace(_lista_dic().avisos[0], numero=527))   # con el id del 528
        self.assertIn("es del aviso 528 de 2026", logs.output[0])
        self.assertEqual([x for x, _ in m], [1, 2, 3])

    def test_mapas_cancelados_se_saltan(self):
        a = _lista_dic().avisos[0]
        r = deepcopy(DETALLE_528)
        r["data"]["weatherWarning"]["maps"][1]["cancelled"] = True
        falso, _ = _api(detalles=(r,))
        with mock.patch.object(_http, "get_bytes", falso):
            self.assertEqual([x for x, _ in fuente.mapas_wfs(a)], [1, 3])
        for m in r["data"]["weatherWarning"]["maps"]:
            m["cancelled"] = True
        fuente.nueva_corrida()   # el detalle de arriba quedó guardado para esta corrida
        falso, _ = _api(detalles=(r,), wfs=_wfs_528)
        with mock.patch.object(_http, "get_bytes", falso), self.assertRaisesRegex(ValueError, "ningún mapa"):
            fuente.areas_aviso(a)

    def test_sin_id_se_agrupa_por_nivel_y_se_piden_todos_los_mapas(self):
        urls = []

        def falso(url, max_bytes=None):
            urls.append(url)
            return WFS_376[int(_params(url)["viewparams"].split("_")[1])]

        with mock.patch.object(_http, "get_bytes", falso):
            areas, descartados = fuente.areas_aviso(_aviso())
        self.assertEqual(descartados, 0)
        self.assertEqual(len(urls), 2)   # 23 y 24: un mapa por día
        p = _params(urls[0])
        self.assertEqual((p["typeName"], p["viewparams"], p["cql_filter"], p["outputFormat"]),
                         ("g_aviso:view_aviso", "qry:376_1_2026", "nivel<>'Nivel 1'", "application/json"))
        self.assertTrue(urls[0].startswith("https://idesep.senamhi.gob.pe/geoserver/g_aviso/ows?"))
        self.assertEqual([(a.mapa, a.nivel, len(a.geometrias)) for a in areas], [(1, 2, 2), (2, 2, 1)])
        self.assertEqual((areas[1].inicio, areas[1].fin),
                         (datetime(2026, 9, 24, 5, tzinfo=UTC), datetime(2026, 9, 25, 4, 59, 59, tzinfo=UTC)))

    def test_excepcion_de_geoserver_es_falla_y_no_se_reintenta(self):
        llamadas = []

        def falso(url, max_bytes=None):
            llamadas.append(url)
            return EXCEPCION_XML

        with mock.patch.object(_http, "get_bytes", falso), self.assertRaises(ValueError):
            fuente.areas_aviso(_aviso())
        self.assertEqual(len(llamadas), 1)

    def test_features_sin_nivel_fecha_o_geometria(self):
        malas = [_feature("Nivel 1", "2026-09-23T05:00:00Z", "2026-09-24T04:59:59Z"),
                 _feature("Nivel 2", "", "2026-09-24T04:59:59Z"),
                 _feature("Nivel 2", "2026-09-23T05:00:00Z", "2026-09-24T04:59:59Z", nro=375),
                 dict(_feature("Nivel 2", "2026-09-23T05:00:00Z", "2026-09-24T04:59:59Z"), geometry=None)]
        areas, descartados = fuente.areas_de_features(_aviso(), 1, malas)
        self.assertEqual((areas, descartados), ([], 4))

    def test_lluvia_24h_rige_desde_las_13_de_lima(self):
        feats = [_feature_24h("Nivel 2"), _feature_24h("Nivel 2", lon=-70.0), _feature_24h("Nivel 3"),
                 _feature_24h("Nivel 2", fecha="2026-09-21Z")]   # uno viejo: se ignora
        areas = fuente.areas_de_features_24h(feats)
        self.assertEqual(sorted((a.nivel, len(a.geometrias)) for a in areas), [(2, 2), (3, 1)])
        a = areas[0]
        self.assertEqual((a.tipo, a.anio, a.numero, a.mapa), ("lluvia24h", 2026, None, 1))
        self.assertEqual((a.inicio, a.fin), (datetime(2026, 9, 22, 18, tzinfo=UTC), datetime(2026, 9, 23, 18, tzinfo=UTC)))

    def test_lluvia_24h_url(self):
        with mock.patch.object(_http, "get_bytes", return_value=_fc(_feature_24h("Nivel 2"))) as m:
            [area] = fuente.aviso_24h(HOY)
        p = _params(m.call_args.args[0])
        self.assertEqual((p["typeName"], p["cql_filter"]), ("g_prono_pp_24h:view_aviso24h", "nivel<>'Nivel 1'"))
        self.assertEqual(area.nivel, 2)
        m.assert_called_once()   # con zonas no hace falta la consulta liviana
        self.assertEqual(fuente.URL_AVISO_24H, "https://www.senamhi.gob.pe/?p=aviso-24H")   # el enlace de siempre

    def test_mapa_sin_poligonos_validos_es_falla(self):
        # El 376 sigue en la lista, pero su mapa 2 viene vacío o con solo registros erróneos.
        casos = {
            "vacío": _fc(),
            "solo descartados": _fc(_feature("Nivel 2", "2026-08-24T05:00:00Z", "2026-08-25T04:59:59Z", mapa=2)),
        }
        for caso, mapa_2 in casos.items():
            respuestas = {1: WFS_376[1], 2: mapa_2}
            with mock.patch.object(_http, "get_bytes", lambda url, max_bytes=None, r=respuestas:
                                   r[int(_params(url)["viewparams"].split("_")[1])]), \
                 self.assertRaisesRegex(ValueError, "polígonos válidos del mapa 2 de 2", msg=caso):
                fuente.areas_aviso(_aviso())

    def test_lluvia_24h_vacia_se_confirma_con_la_vista_liviana(self):
        # Filtrada vacía y la vista completa (solo Nivel 1) es de hoy: no hay zonas con aviso.
        falso, urls = _wfs_24h(_fc(), _liviana_24h("2026-09-22Z", "2026-09-22Z"))
        with mock.patch.object(_http, "get_bytes", falso):
            self.assertEqual(fuente.aviso_24h(HOY), [])
        self.assertEqual(len(urls), 2)
        p = _params(urls[1][0])
        self.assertEqual((p["typeName"], p["propertyName"], p["outputFormat"]),
                         ("g_prono_pp_24h:view_aviso24h", "nivel,fecha", "application/json"))
        self.assertNotIn("cql_filter", p)
        self.assertEqual(urls[1][1], fuente.MAX_LIVIANO_BYTES)
        # la de ayer todavía vale: rige hasta las 13:00 de hoy y la de hoy puede salir tarde
        falso, _ = _wfs_24h(_fc(), _liviana_24h("2026-09-21Z"))
        with mock.patch.object(_http, "get_bytes", falso):
            self.assertEqual(fuente.aviso_24h(HOY), [])

    def test_lluvia_24h_vista_vacia_o_detenida_es_falla(self):
        casos = {
            "vino vacía": _wfs_24h(_fc(), _fc())[0],
            "no se actualiza desde el 2026-09-20": _wfs_24h(_fc(), _liviana_24h("2026-09-20Z", "2026-09-19Z"))[0],
            # con zonas, pero de antes de ayer: tampoco es el aviso vigente
            "no se actualiza desde el 2026-09-19": _wfs_24h(_fc(_feature_24h("Nivel 2", fecha="2026-09-19Z")))[0],
        }
        for mensaje, falso in casos.items():
            with mock.patch.object(_http, "get_bytes", falso), self.assertRaisesRegex(ValueError, mensaje):
                fuente.aviso_24h(HOY)


class TestLenguaje(unittest.TestCase):
    def test_rangos_en_hora_de_peru(self):
        casos = [
            ((2026, 9, 23, 5), (2026, 9, 25, 4, 59, 59), "del 23 al 24 set"),
            ((2026, 9, 23, 5), (2026, 9, 24, 4, 59, 59), "el 23 set"),
            ((2026, 9, 30, 5), (2026, 10, 3, 5), "del 30 set al 2 oct"),
            ((2026, 9, 24, 15), (2026, 9, 27, 4, 59, 59), "desde las 10:00 del 24 set hasta el 26 set"),
            ((2026, 9, 22, 18), (2026, 9, 23, 18), "desde las 13:00 del 22 set hasta las 13:00 del 23 set"),
        ]
        for ini, fin, esperado in casos:
            self.assertEqual(tarea.rango_peru(datetime(*ini, tzinfo=UTC), datetime(*fin, tzinfo=UTC)), esperado)

    def test_detalle_con_intensidad_del_parrafo_oficial(self):
        self.assertEqual(
            tarea.detalle_meteorologico(TITULO_376, GENERAL_376,
                                        datetime(2026, 9, 23, 5, tzinfo=UTC), datetime(2026, 9, 25, 4, 59, 59, tzinfo=UTC)),
            "Lluvias de ligera a moderada intensidad en la sierra norte y costa norte, del 23 al 24 set")
        # con los párrafos de la API (18-12-2026)
        ini = datetime(2026, 12, 19, 5, tzinfo=UTC)
        self.assertEqual(
            tarea.detalle_meteorologico("LLUVIA EN LA SELVA", fuente.parse_detalle(DETALLE_528).texto.general,
                                        ini, ini + timedelta(days=3, seconds=-1)),
            "Lluvias de ligera a fuerte intensidad en la selva, del 19 al 21 dic")
        self.assertEqual(
            tarea.detalle_meteorologico("LLOVIZNA EN LA COSTA SUR", fuente.parse_detalle(DETALLE_523).texto.general,
                                        ini - timedelta(days=1), ini + timedelta(days=2, seconds=-1)),
            "Llovizna de moderada a fuerte intensidad en la costa sur, del 18 al 20 dic")

    def test_detalle_sin_parrafo_y_con_departamentos(self):
        ini, fin = datetime(2026, 9, 23, 5, tzinfo=UTC), datetime(2026, 9, 24, 5, tzinfo=UTC)
        self.assertEqual(tarea.detalle_meteorologico("LLUVIA EN TUMBES Y PIURA", None, ini, fin),
                         "Lluvias en Tumbes y Piura, el 23 set")
        self.assertEqual(tarea.detalle_meteorologico("PRECIPITACIONES EN LA SIERRA (ACTUALIZACIÓN DEL AVISO 338)",
                                                     "Se esperan lluvias de moderada a fuerte intensidad.", ini, fin),
                         "Lluvias de moderada a fuerte intensidad en la sierra, el 23 set")
        self.assertEqual(tarea.detalle_meteorologico("NEVADA EN LA SIERRA SUR", None, ini, fin),
                         "Nevadas en la sierra sur, el 23 set")

    def test_intensidad_solo_de_la_primera_oracion(self):
        self.assertIsNone(tarea.intensidad("Se prevé lluvia en la sierra. Vientos de fuerte intensidad."))
        self.assertEqual(tarea.intensidad("llovizna de moderada a fuerte   intensidad en la costa"),
                         "de moderada a fuerte intensidad")

    def test_detalle_24h(self):
        self.assertEqual(tarea.detalle_24h(3, datetime(2026, 9, 22, 18, tzinfo=UTC), datetime(2026, 9, 23, 18, tzinfo=UTC)),
                         "Lluvia de intensidad fuerte, con posibles aniegos e inundaciones (pronóstico de 24 h), "
                         "desde las 13:00 del 22 set hasta las 13:00 del 23 set")


D23, D24, D25, D26 = (datetime(2026, 9, d, 5, tzinfo=UTC) for d in (23, 24, 25, 26))


def _lluvia(numero=376, mapa=1, nivel=2, inicio=D23, fin=D24, departamentos=("Cajamarca",), titulo=TITULO_376,
            descripcion=None, estaciones=None, ciudades=None, tipo="meteorologico"):
    """
    Fila de SQL_LLUVIA_VIGENTE (un área de lluvia sin terminar): estaciones {departamento: [códigos
    dentro del área]}, ciudades {departamento: metros del área a su ciudad de referencia}.
    """
    return (tipo, 2026, numero, mapa, nivel, titulo, descripcion, inicio, fin, list(departamentos),
            estaciones or {}, ciudades or {})


def _areas(*filas):
    return [tarea.area_lluvia(f) for f in filas]


def _resumen_alertas(alertas):
    return [(a["referencia"], a["zona"], a["nivel"], a["desde"], a["hasta"], a["cobertura"], a["en_capital"])
            for a in alertas]


# 522 del 18-12-2026 (recortado): Cajamarca naranja el 18 y rojo desde el 19 en un rincón lejos de
# su ciudad; Piura y Tumbes rojos desde el 18. Horas de Lima: cada mapa de 00:00 a 23:59:59.
M522 = [datetime(2026, 12, d, 5, tzinfo=UTC) for d in (18, 19, 20)]
F522 = [m + timedelta(hours=23, minutes=59, seconds=59) for m in M522]
CAJAMARCA_100 = [f"caj{i:03d}" for i in range(100)]
AREAS_522 = [
    _lluvia(522, 1, 2, M522[0], F522[0], ["Cajamarca", "Piura"], titulo="PRECIPITACIONES EN LA COSTA NORTE Y CENTRO",
            estaciones={"Cajamarca": CAJAMARCA_100[:30], "Piura": ["piu1"]}),
    _lluvia(522, 1, 3, M522[0], F522[0], ["Cajamarca", "Piura"], titulo="PRECIPITACIONES EN LA COSTA NORTE Y CENTRO",
            estaciones={"Cajamarca": CAJAMARCA_100[30:55], "Piura": ["piu2"]}),
    _lluvia(522, 1, 4, M522[0], F522[0], ["Piura", "Tumbes"], titulo="PRECIPITACIONES EN LA COSTA NORTE Y CENTRO",
            estaciones={"Piura": ["piu3"], "Tumbes": ["tum1"]}, ciudades={"Piura": 0, "Tumbes": 1200}),
    _lluvia(522, 2, 3, M522[1], F522[1], ["Cajamarca"], titulo="PRECIPITACIONES EN LA COSTA NORTE Y CENTRO",
            estaciones={"Cajamarca": CAJAMARCA_100[55:82]}),
    _lluvia(522, 2, 4, M522[1], F522[1], ["Cajamarca"], titulo="PRECIPITACIONES EN LA COSTA NORTE Y CENTRO",
            estaciones={"Cajamarca": CAJAMARCA_100[82:83]}),
]


class TestAlertas(unittest.TestCase):
    def test_una_fila_por_mapa_departamento_y_nivel(self):
        h24 = (datetime(2026, 9, 22, 18, tzinfo=UTC), datetime(2026, 9, 23, 18, tzinfo=UTC))
        filas = _areas(
            _lluvia(376, 1, 2, D23, D24, ["Cajamarca", "Piura"], estaciones={"Cajamarca": ["c1", "c2"], "Piura": ["p1"]}),
            _lluvia(376, 1, 3, D23, D24, ["Cajamarca"], estaciones={"Cajamarca": ["c2", "c3"]},
                    ciudades={"Cajamarca": 1500}),
            _lluvia(376, 2, 2, D24, D25, ["Cajamarca"], estaciones={"Cajamarca": ["c1"]}, ciudades={"Cajamarca": 2500}),
            _lluvia(None, 1, 2, *h24, ["Cajamarca"], titulo=tarea.TITULO_24H, tipo="lluvia24h"),
            _lluvia(380, 1, 4, D23, D24, [], titulo="LLUVIA EN LA SELVA"),   # sin departamentos: sin filas
        )
        alertas = tarea.alertas_de_avisos(filas, {"Cajamarca": 10, "Piura": 4})
        self.assertEqual(_resumen_alertas(alertas), [
            ("SENAMHI lluvia 24h", "Cajamarca", "aviso", *h24, 0.0, False),
            # el amarillo del 23 cuenta también lo naranja (acumulado): 3 de 10 estaciones y la ciudad
            ("SENAMHI aviso 376", "Cajamarca", "aviso", D23, D24, 0.3, True),
            ("SENAMHI aviso 376", "Piura", "aviso", D23, D24, 0.25, False),
            ("SENAMHI aviso 376", "Cajamarca", "alerta", D23, D24, 0.2, True),
            # el 24 es otro día: su propia cobertura, y la ciudad queda a 2,5 km
            ("SENAMHI aviso 376", "Cajamarca", "aviso", D24, D25, 0.1, False),
        ])
        self.assertEqual(alertas[0]["detalle"], "Lluvia de intensidad moderada (pronóstico de 24 h), desde las 13:00 "
                                                "del 22 set hasta las 13:00 del 23 set")
        # el día y su nivel, y el texto general con la vigencia del aviso en ese departamento
        self.assertEqual(alertas[1]["detalle"], "Lluvias de nivel amarillo el miércoles 23 set. Lluvias en la sierra "
                                                "norte y costa norte, del 23 al 24 set")
        self.assertEqual(alertas[2]["detalle"], "Lluvias de nivel amarillo el miércoles 23 set. Lluvias en la sierra "
                                                "norte y costa norte, el 23 set")
        self.assertEqual(alertas[3]["detalle"], "Lluvias de nivel naranja el miércoles 23 set. Lluvias en la sierra "
                                                "norte y costa norte, del 23 al 24 set")
        self.assertEqual(alertas[4]["detalle"], "Lluvias de nivel amarillo el jueves 24 set. Lluvias en la sierra "
                                                "norte y costa norte, del 23 al 24 set")
        self.assertEqual(set(alertas[0]), {"referencia", "zona", "nivel", "detalle", "desde", "hasta", "cobertura",
                                           "en_capital"})

    def test_rojo_es_emergencia(self):
        [a] = tarea.alertas_de_avisos(_areas(_lluvia(1, nivel=4, departamentos=["Tumbes"])), {})
        self.assertEqual((a["nivel"], a["cobertura"], a["en_capital"]), ("emergencia", None, False))
        # la cobertura no pasa de 1 (check de la BD) aunque estacion cambie entre las dos consultas
        [a] = tarea.alertas_de_avisos(_areas(_lluvia(1, departamentos=["Tumbes"], estaciones={"Tumbes": ["t1", "t2"]})),
                                      {"Tumbes": 1})
        self.assertEqual(a["cobertura"], 1.0)
        # un nombre que no es de los 24 departamentos ni el Callao (sin ciudad de referencia): en_capital desconocido
        [a] = tarea.alertas_de_avisos(_areas(_lluvia(1, nivel=4, departamentos=["Atlántida"])), {})
        self.assertIsNone(a["en_capital"])

    def test_el_dia_rojo_no_adelanta_la_emergencia(self):
        # Antes: una sola alerta por aviso y departamento con el nivel más alto de todos sus días, así
        # que Cajamarca era 'emergencia' desde el 18 por un rojo del 19. Ahora cada día es una fila con
        # su desde: el 18 Cajamarca es amarillo y naranja; el rojo empieza el 19 a las 00:00 de Lima, y
        # toca 1 de sus 100 estaciones lejos de la ciudad (titular y push lo cuentan como 'aviso')
        alertas = tarea.alertas_de_avisos(_areas(*AREAS_522), {"Cajamarca": 100, "Piura": 65, "Tumbes": 20})
        cajamarca = [x for x in _resumen_alertas(alertas) if x[1] == "Cajamarca"]
        self.assertEqual(cajamarca, [
            ("SENAMHI aviso 522", "Cajamarca", "aviso", M522[0], F522[0], 0.55, False),
            ("SENAMHI aviso 522", "Cajamarca", "alerta", M522[0], F522[0], 0.25, False),
            ("SENAMHI aviso 522", "Cajamarca", "alerta", M522[1], F522[1], 0.28, False),
            ("SENAMHI aviso 522", "Cajamarca", "emergencia", M522[1], F522[1], 0.01, False),
        ])
        inicio_19 = datetime(2026, 12, 19, 0, 0, tzinfo=HORA_PERU)
        self.assertTrue(all(x[3] >= inicio_19 for x in cajamarca if x[2] == "emergencia"))
        self.assertEqual([x[2:] for x in _resumen_alertas(alertas) if x[1] == "Tumbes"],
                         [("emergencia", M522[0], F522[0], 0.05, True)])
        self.assertEqual(alertas[-1]["detalle"], "Lluvias de nivel rojo el sábado 19 dic. Lluvias en la costa norte y "
                                                 "centro, del 18 al 19 dic")

    def test_lluvia_24h_de_13_a_13(self):
        h24 = (datetime(2026, 12, 18, 18, tzinfo=UTC), datetime(2026, 12, 19, 18, tzinfo=UTC))
        [a] = tarea.alertas_de_avisos(_areas(_lluvia(None, 1, 4, *h24, ["Piura"], titulo=tarea.TITULO_24H,
                                                     tipo="lluvia24h", estaciones={"Piura": ["p1", "p2"]})),
                                      {"Piura": 8})
        self.assertEqual(_resumen_alertas([a]), [("SENAMHI lluvia 24h", "Piura", "emergencia", *h24, 0.25, False)])
        self.assertEqual(a["detalle"], "Lluvia de intensidad extrema, con posibles inundaciones (pronóstico de 24 h), "
                                       "desde las 13:00 del 18 dic hasta las 13:00 del 19 dic")

    def test_callao_y_ciudades_cerca_del_area(self):
        # Lima Metropolitana: el Callao no tiene estaciones de SENAMHI; entra si el área pasa a 8 km o
        # menos de su ciudad, y "llega a la ciudad" con la regla de todos (2 km). Un área que contiene
        # la ciudad de un departamento sin estaciones dentro también se la asigna.
        areas = _areas(
            _lluvia(400, 1, 2, departamentos=["Lima"], ciudades={"Lima": 0, "Callao": 6500}),
            _lluvia(400, 1, 3, departamentos=["Lima"], ciudades={"Lima": 900, "Callao": 1800}),
            _lluvia(400, 2, 2, D24, D25, departamentos=["Lima"], ciudades={"Callao": 8200, "Huánuco": 2000}),
            _lluvia(401, 1, 2, departamentos=["Lima"], ciudades={"Callao": 5000}),     # no se bajó en esta corrida
        )
        api = {a.clave: None for a in areas if a.numero == 400}
        avisos = []
        departamentos = tarea.departamentos_de_areas(areas, api, avisos)
        self.assertEqual(departamentos, {
            ("meteorologico", 2026, 400, 1, 2): ["Callao", "Lima"],
            ("meteorologico", 2026, 400, 1, 3): ["Callao", "Lima"],
            ("meteorologico", 2026, 400, 2, 2): ["Huánuco", "Lima"],      # el Callao a 8,2 km no
        })
        self.assertEqual(avisos, [])
        areas = [a._replace(departamentos=departamentos.get(a.clave, a.departamentos)) for a in areas]
        callao = [x for x in _resumen_alertas(tarea.alertas_de_avisos(areas, {"Lima": 112})) if x[1] == "Callao"]
        self.assertEqual(callao, [("SENAMHI aviso 400", "Callao", "aviso", D23, D24, None, True),
                                  ("SENAMHI aviso 400", "Callao", "alerta", D23, D24, None, True)])
        # a 6,5 km: entra, pero no llega a su ciudad
        [a] = tarea.alertas_de_avisos(_areas(_lluvia(400, 1, 2, departamentos=["Callao"], ciudades={"Callao": 6500})), {})
        self.assertEqual((a["zona"], a["en_capital"], a["cobertura"]), ("Callao", False, None))

    def test_departamentos_que_nombra_la_api(self):
        # el detalle nombra CAJAMARCA, PIURA, TUMBES y CALLAO en el mapa: Lambayeque (con estaciones dentro del
        # naranja) se cae y se anota; Piura y Tumbes (sin estaciones en el mapa) van al área de menor nivel;
        # el Callao a menos de 8 km se queda aunque no lo nombre
        areas = _areas(
            _lluvia(522, 1, 2, departamentos=["Cajamarca"], ciudades={"Callao": 7000}),
            _lluvia(522, 1, 3, departamentos=["Cajamarca", "Lambayeque"]),
            _lluvia(522, 2, 3, D24, D25, departamentos=["Cajamarca", "Lambayeque"]),
        )
        nombres = ("CAJAMARCA", "PIURA", "TUMBES", "NO EXISTE")
        api = {areas[0].clave: nombres, areas[1].clave: nombres, areas[2].clave: None}
        avisos = []
        with self.assertLogs("backend.ingesta.departamentos", logging.WARNING):   # 'NO EXISTE' se avisa en el log
            departamentos = tarea.departamentos_de_areas(areas, api, avisos)
        self.assertEqual(departamentos, {
            ("meteorologico", 2026, 522, 1, 2): ["Cajamarca", "Callao", "Piura", "Tumbes"],
            ("meteorologico", 2026, 522, 1, 3): ["Cajamarca"],
            ("meteorologico", 2026, 522, 2, 3): ["Cajamarca", "Lambayeque"],   # sin la lista de la API: lo de antes
        })
        self.assertEqual(avisos, ["aviso 522 mapa 1: el detalle de SENAMHI no nombra Lambayeque en ese mapa; no se le "
                                  "asigna el área de nivel 3 (la tocan sus estaciones o su ciudad)"])
        # una lista sin ningún nombre conocido no manda
        api = {areas[0].clave: ("NO EXISTE",), areas[1].clave: ("NO EXISTE",)}
        departamentos = tarea.departamentos_de_areas(areas, api, [])
        self.assertEqual(departamentos[areas[1].clave], ["Cajamarca", "Lambayeque"])

    def test_conservar_24h(self):
        # hasta cuándo siguen las alertas de 24 h ya escritas que están en curso (las del aviso anterior)
        nuevo = _lluvia(None, 1, 2, TRECE_23, TRECE_23 + timedelta(days=1), ["Piura"], titulo=tarea.TITULO_24H,
                        tipo="lluvia24h")
        anterior = _lluvia(None, 1, 2, TRECE_23 - timedelta(days=1), TRECE_23, ["Piura"], titulo=tarea.TITULO_24H,
                           tipo="lluvia24h")
        # el nuevo ya está guardado y aún no empieza: hasta su inicio
        self.assertEqual(tarea.conservar_24h(_areas(nuevo, LLUVIA_376), ONCE_23), TRECE_23)
        # el guardado ya empezó (es el que rige y sus alertas se reescriben): ninguna
        self.assertIsNone(tarea.conservar_24h(_areas(anterior), ONCE_23))
        self.assertIsNone(tarea.conservar_24h(_areas(nuevo), TRECE_23))
        self.assertIsNone(tarea.conservar_24h(_areas(nuevo), CATORCE_23))
        # sin ninguno guardado (el último vino sin zonas): antes de las 13:00 de Lima rige el de ayer
        self.assertEqual(tarea.conservar_24h(_areas(LLUVIA_376), ONCE_23), TRECE_23)
        self.assertEqual(tarea.conservar_24h([], datetime(2026, 9, 23, 5, 30, tzinfo=UTC)), TRECE_23)   # 00:30 de Lima
        self.assertIsNone(tarea.conservar_24h([], CATORCE_23))
        self.assertIsNone(tarea.conservar_24h([], datetime(2026, 9, 23, 4, tzinfo=UTC) + timedelta(days=1)))   # 23:00

    def test_dia_del_mapa(self):
        lima = HORA_PERU
        casos = (
            ((datetime(2026, 12, 20, 0, 0, tzinfo=lima), datetime(2026, 12, 20, 23, 59, 59, tzinfo=lima)), "el domingo 20 dic"),
            ((datetime(2026, 12, 20, 0, 0, tzinfo=lima), datetime(2026, 12, 21, 0, 0, tzinfo=lima)), "el domingo 20 dic"),
            ((datetime(2026, 12, 18, 13, 0, tzinfo=lima), datetime(2026, 12, 18, 23, 59, tzinfo=lima)),
             "el viernes 18 dic desde las 13:00"),
            ((datetime(2026, 12, 21, 0, 0, tzinfo=lima), datetime(2026, 12, 21, 18, 0, tzinfo=lima)),
             "el lunes 21 dic hasta las 18:00"),
            ((datetime(2026, 12, 21, 6, 0, tzinfo=lima), datetime(2026, 12, 21, 18, 0, tzinfo=lima)),
             "el lunes 21 dic de 06:00 a 18:00"),
            ((datetime(2026, 12, 18, 13, 0, tzinfo=lima), datetime(2026, 12, 19, 13, 0, tzinfo=lima)),
             "desde las 13:00 del 18 dic hasta las 13:00 del 19 dic"),
        )
        for (i, f), texto in casos:
            self.assertEqual(tarea.cuando(i.astimezone(UTC), f.astimezone(UTC)), texto)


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
        if sql == tarea.SQL_BORRAR_ALERTAS_AVISO:   # el where de la sentencia, con now() = la hora de la corrida
            c, ref, hasta = self.conn, params["ref_24h"], params["conservar_24h"]
            c.alertas = [a for a in c.alertas if not a["referencia"].startswith("SENAMHI ")
                         or (a["referencia"] == ref and None not in (a["hasta"], hasta) and c.ahora < a["hasta"] <= hasta)]

    def executemany(self, sql, filas):
        filas = list(filas)
        self.conn.registro.append((sql, filas))
        if sql == tarea.SQL_ALERTA_AVISO:
            self.conn.alertas += filas

    def fetchone(self):
        assert self.ultima == tarea.SQL_HAY_TABLA, self.ultima
        return (self.conn.hay_tabla, self.conn.hay_tabla and self.conn.hay_columnas)

    def fetchall(self):
        if self.ultima == tarea.SQL_PREVIOS:
            return self.conn.previos
        if self.ultima == tarea.SQL_PREVIOS_V1:   # sin las columnas de íconos
            return [p[:4] for p in self.conn.previos]
        if self.ultima == tarea.SQL_ESTACIONES_DEPTO:
            return list(self.conn.totales.items())
        assert self.ultima == tarea.SQL_LLUVIA_VIGENTE, self.ultima
        return self.conn.lluvia


class _Conexion:
    """Anota cada sentencia. SQL_PREVIOS devuelve `previos`; SQL_LLUVIA_VIGENTE, `lluvia`
    (las filas que la BD tendría después de insertar, ver _lluvia); SQL_ESTACIONES_DEPTO,
    `totales`; SQL_HAY_TABLA, `hay_tabla` y `hay_columnas` (la migración de íconos). `alertas`:
    las filas de la tabla alerta (dicts con referencia y hasta, al menos), que SQL_BORRAR_ALERTAS_AVISO
    y SQL_ALERTA_AVISO cambian; `ahora` hace de now() (correr lo fija)."""

    def __init__(self, previos=(), lluvia=(), hay_tabla=True, hay_columnas=True, totales=None, alertas=()):
        self.previos, self.lluvia, self.registro = list(previos), list(lluvia), []
        self.hay_tabla, self.hay_columnas = hay_tabla, hay_columnas
        self.totales = {"Cajamarca": 100, "Piura": 65, "Lima": 112} if totales is None else totales
        self.alertas, self.ahora = [dict(a) for a in alertas], None

    def cursor(self):
        return _Cursor(self)

    def params(self, sql):
        return [p for s, p in self.registro if s == sql]


def _area(numero=376, mapa=1, nivel=2, inicio=D23, fin=D24, tipo="meteorologico"):
    return fuente.Area(tipo=tipo, anio=2026, numero=numero, mapa=mapa, nivel=nivel, inicio=inicio,
                       fin=fin, geometrias=[{"type": "MultiPolygon", "coordinates": [_anillo(-78.6, -7.2)]}])


def _previo(numero, horas, general=None, dias=None, incompleto=False, ahora=AHORA):
    """Fila de SQL_PREVIOS: guardado hace `horas`; dias como los da jsonb_object_agg."""
    return (2026, numero, ahora - timedelta(hours=horas), general,
            {str(m): t for m, t in (dias or {}).items()}, incompleto)


A376 = _aviso()
A377 = _aviso(377, date(2026, 9, 24), date(2026, 9, 26), "INCREMENTO DE TEMPERATURA DIURNA EN LA SELVA")
A374 = _aviso(374, date(2026, 9, 20), date(2026, 9, 22), "LLOVIZNA EN LA COSTA CENTRO Y SUR")
ANTERIOR = fuente.Aviso(numero=370, anio=2026, titulo="INCREMENTO DE VIENTO EN LA COSTA", estado="vigente",
                        emision=date(2026, 9, 15), inicio=date(2026, 9, 17), fin=date(2026, 9, 19), nivel=3)
LLUVIA_376 = _lluvia(376, 1, 2, D23, D24, ["Cajamarca"], descripcion="de ligera a moderada intensidad",
                     estaciones={"Cajamarca": ["c1", "c2"]})
LLUVIA_24H = _lluvia(None, 1, 2, datetime(2026, 9, 22, 18, tzinfo=UTC), datetime(2026, 9, 23, 18, tzinfo=UTC),
                     ["Cajamarca", "Piura"], titulo=tarea.TITULO_24H, tipo="lluvia24h")
AREAS_24H = [_area(None, nivel=2, tipo="lluvia24h", inicio=datetime(2026, 9, 22, 18, tzinfo=UTC),
                   fin=datetime(2026, 9, 23, 18, tzinfo=UTC))]
A375 = _aviso(375, date(2026, 9, 23), date(2026, 9, 25), "INCREMENTO DE TEMPERATURA DIURNA EN LA COSTA Y SIERRA")
# Parámetros de SQL_BORRAR_ALERTAS_AVISO cuando no se conserva ninguna alerta de 24 h: se borran todas.
BORRAR_TODAS = {"ref_24h": "SENAMHI lluvia 24h", "conservar_24h": None}
# El aviso de 24 h del 23 de setiembre rige desde las 13:00 de Lima (18:00 UTC); el del 22, hasta esa hora.
TRECE_23 = datetime(2026, 9, 23, 18, tzinfo=UTC)
ONCE_23, DOCE_23, CATORCE_23 = (TRECE_23 + timedelta(hours=h) for h in (-2, -1, 1))


def _por_mapa(**mapas):
    """areas_aviso simulado: un área de nivel 2 por mapa (el 1 es del 23); mapas={'375': 3}."""
    def areas(a):
        n = mapas.get(str(a.numero), 1)
        return [_area(a.numero, m, inicio=D23 + timedelta(days=m - 1), fin=D24 + timedelta(days=m - 1))
                for m in range(1, n + 1)], 0
    return areas


def _por_aviso(**errores):
    """areas_aviso simulado: el 376 con dos días, el 377 con uno; errores={'376': excepción}."""
    def areas(a):
        if str(a.numero) in errores:
            raise errores[str(a.numero)]
        if a.numero == 376:
            return [_area(376, 1, inicio=D23, fin=D24), _area(376, 2, inicio=D24, fin=D25)], 0
        return [_area(a.numero, 1, inicio=D24, fin=D25)], 3
    return areas


def _por_dias(a):
    """areas_aviso simulado para los avisos de la lista: un área de nivel 2 por día de vigencia."""
    return [_area(a.numero, m, inicio=a.inicio_utc + timedelta(days=m - 1), fin=a.inicio_utc + timedelta(days=m))
            for m in range(1, a.mapas + 1)], 0


class TestFilaArea(unittest.TestCase):
    def test_parrafo_de_otro_dia_no_se_guarda(self):
        # el mapa 2 del 375 es del jueves 24, pero su párrafo dice "El martes 22"
        notas = tarea.notas_lectura()
        texto = TEXTOS[(2026, 375)]
        filas = [tarea._fila_area(_area(375, m, nivel, inicio=D23 + timedelta(days=m - 1), fin=D24 + timedelta(days=m - 1)),
                                  A375, texto, notas)
                 for m in (1, 2, 3) for nivel in (2, 3)]
        self.assertEqual([f["texto_dia"] is not None for f in filas], [True, True, False, False, True, True])
        self.assertTrue(filas[0]["texto_dia"].startswith("El miércoles 23 de setiembre"))
        self.assertEqual(notas["fecha_no_coincide"], ["aviso 375 mapa 2"])   # una vez, aunque tenga 2 niveles
        # no es de lluvia: sin ícono ni lectura, pero con su párrafo general
        self.assertEqual({(f["icono"], f["lectura"]) for f in filas}, {(None, None)})
        self.assertTrue(filas[0]["descripcion"].startswith("El SENAMHI informa que, desde el miércoles 23"))
        self.assertEqual((notas["iconos"], notas["mm_literal"], notas["sin_general"]), ({}, [], []))

    def test_376_con_icono_lectura_y_texto_del_dia(self):
        notas = tarea.notas_lectura()
        fila = tarea._fila_area(_area(376, 1), A376, TEXTOS[(2026, 376)], notas)
        self.assertEqual((fila["icono"], fila["texto_dia"], fila["descripcion"]), ("gota", DIAS_376[1], GENERAL_376))
        leido = json.loads(fila["lectura"])
        self.assertEqual((leido["v"], leido["fenomeno"], leido["descargas"], leido["una_region"]), (1, "lluvia", "si", False))
        self.assertEqual([(m["lugar"], m["hasta"]) for m in leido["montos"]],
                         [("Tumbes", 12), ("Costa de Piura", 6), ("Sierra norte", 15)])
        self.assertIn("ráfagas de viento", leido["frase_descargas"])   # el jsonb guarda las tildes tal cual
        self.assertEqual(notas, {"iconos": {"376": "gota"}, "fecha_no_coincide": [], "mm_literal": [], "sin_general": []})

    def test_528_de_la_api_con_rayo_montos_y_enlace(self):
        # De la lista y el detalle reales del 18-12-2026 a las filas de aviso_senamhi.
        a528 = _lista_dic().avisos[0]
        texto = fuente.parse_detalle(DETALLE_528).texto
        notas = tarea.notas_lectura()
        d19 = datetime(2026, 12, 19, 5, tzinfo=UTC)
        filas = [tarea._fila_area(_area(528, m, inicio=d19 + timedelta(days=m - 1), fin=d19 + timedelta(days=m)),
                                  a528, texto, notas) for m in (1, 2, 3)]
        self.assertEqual({f["icono"] for f in filas}, {"gota_rayo"})   # una región (selva) con descargas
        self.assertEqual([f["texto_dia"] for f in filas], [texto.dias[1], texto.dias[2], texto.dias[3]])
        self.assertEqual({(f["url"], f["titulo"], f["tema"], f["emision"], f["descripcion"]) for f in filas},
                         {(f"{PAGINA}29471", "LLUVIA EN LA SELVA", "lluvia", date(2026, 12, 17), texto.general)})
        leido = json.loads(filas[0]["lectura"])
        self.assertEqual([(m["lugar"], m["desde"], m["hasta"]) for m in leido["montos"]],
                         [("Selva centro", 30, 45), ("Selva sur", 40, 80)])
        self.assertEqual((leido["descargas"], leido["rafagas"]), ("si", {"forma": "cercanas a", "kmh": 55}))
        self.assertEqual(notas, {"iconos": {"528": "gota_rayo"}, "fecha_no_coincide": [], "mm_literal": [],
                                 "sin_general": []})

    def test_parrafo_del_dia_sin_mm_leidos_va_literal(self):
        notas = tarea.notas_lectura()
        texto = fuente.TextoAviso(GENERAL_376, {1: "El miércoles 23 de setiembre se esperan acumulados de lluvia "
                                                    "entre los 5 y 14 mm/día."})
        fila = tarea._fila_area(_area(376, 1), A376, texto, notas)
        self.assertIsNotNone(fila["texto_dia"])
        self.assertIsNone(json.loads(fila["lectura"])["montos"])
        self.assertEqual(notas["mm_literal"], ["aviso 376 mapa 1"])

    def test_lluvia_24h(self):
        notas = tarea.notas_lectura()
        fila = tarea._fila_area(AREAS_24H[0], None, None, notas)
        self.assertEqual((fila["icono"], json.loads(fila["lectura"]), fila["texto_dia"]),
                         ("gota", {"v": 1, "fenomeno": "lluvia"}, None))
        self.assertEqual(notas["iconos"], {"24h": "gota"})
        self.assertEqual(fila["url"], fuente.URL_AVISO_24H)

    def test_sql_area_con_anclas_y_columnas_nuevas(self):
        for texto in ("st_maximuminscribedcircle(d.geom)", "from st_dump(g.geom) d", "anclas = excluded.anclas",
                      "texto_dia = excluded.texto_dia", "icono = excluded.icono", "lectura = excluded.lectura",
                      "%(texto_dia)s::text, %(icono)s::text, %(lectura)s::jsonb"):
            self.assertIn(texto, tarea.SQL_AREA)
        self.assertNotIn("texto_dia", tarea.SQL_AREA_V1)
        self.assertNotIn("anclas", tarea.SQL_AREA_V1)
        # las columnas del insert y los valores del select van en el mismo orden
        cols = re.search(r"insert into aviso_senamhi \((.*?)\)", tarea.SQL_AREA, re.S).group(1)
        self.assertTrue(re.sub(r"\s+", " ", cols).endswith("departamentos, texto_dia, icono, lectura, anclas"))

    def test_la_migracion_calcula_las_anclas_igual(self):
        # la migración de íconos completa las filas ya guardadas con la misma subconsulta
        [migracion] = (RAIZ / "supabase" / "migrations").glob("*avisos_iconos.sql")
        sql = migracion.read_text(encoding="utf-8")

        def anclas(texto):
            m = re.search(r"select coalesce\(jsonb_agg.*?x\.km2 >= 300\)", texto, re.S)
            return re.sub(r"\s+", " ", m.group(0))

        self.assertEqual(anclas(sql), anclas(tarea.SQL_AREA).replace("st_dump(g.geom)", "st_dump(a.geom)"))
        for columna in ("texto_dia text", "icono text", "lectura jsonb", "anclas jsonb"):
            self.assertIn(f"add column {columna}", sql)
        self.assertIn("texto_dia, icono, lectura, anclas", sql)   # en la vista aviso_vigente


class TestTarea(unittest.TestCase):
    def setUp(self):
        logging.disable(logging.INFO)
        self.addCleanup(logging.disable, logging.NOTSET)

    def correr(self, conn=None, tabla=None, error_tabla=None, areas=None, a24=None, error_24h=None,
               textos=None, lista=None, ahora=AHORA, parciales=()):
        """lista: respuesta de la API (decodificada), leída con el parse_lista de verdad (en vez
        de `tabla`). textos: lo que devuelve fuente.textos, o una excepción. parciales: lo que
        devuelve fuente.parciales (las fallas que no frenan nada)."""
        conn = conn or _Conexion(lluvia=[LLUVIA_376, LLUVIA_24H])
        conn.registro.clear()                    # una corrida más sobre la misma BD
        conn.ahora = ahora

        @contextmanager
        def falso_conectar():
            yield conn

        tabla = tabla or fuente.TablaAvisos(avisos=[A377, A376, A374, ANTERIOR], filas=10)
        if lista is not None:
            error_tabla = lambda hoy: fuente.parse_lista(lista, hoy)   # noqa: E731
        self.mocks = {
            "tabla_avisos": mock.Mock(return_value=tabla, side_effect=error_tabla),
            "areas_aviso": mock.Mock(side_effect=areas or _por_aviso()),
            "aviso_24h": mock.Mock(return_value=AREAS_24H if a24 is None else a24, side_effect=error_24h),
            "textos": mock.Mock(**({"side_effect": textos} if isinstance(textos, Exception) else
                                   {"return_value": textos or {(2026, 376): fuente.TextoAviso("El SENAMHI informa que...")}})),
            "parciales": mock.Mock(return_value=list(parciales)),
        }
        self.excepcion = None
        with mock.patch.object(tarea, "conectar", falso_conectar), \
             mock.patch.multiple(fuente, **self.mocks):
            try:
                devuelto = tarea.actualizar(ahora=ahora)
            except Exception as e:
                self.excepcion, devuelto = e, None
        [(servicio, datos)] = conn.params(SQL_LATIDO)
        self.assertEqual(servicio, "avisos")
        resumen = json.loads(datos)
        if devuelto is not None:
            self.assertEqual(resumen, devuelto)
        return conn, resumen

    def test_todo_responde(self):
        conn, resumen = self.correr()
        # 374 terminó hoy a las 23:59 de Lima (aún vigente a las 19:48); 370 ya terminó
        self.assertEqual(resumen["vigentes"], [377, 376, 374])
        self.assertEqual((resumen["bajados"], resumen["reusados"]), ([377, 376, 374], []))
        self.assertEqual(resumen["fallas"], [])
        self.assertIn("aviso 377: 3 polígonos descartados (fechas fuera de la vigencia de la tabla o datos incompletos)",
                      resumen["avisos"])
        # nada que conservar: se reemplazan todos los meteorológicos, y también el de 24 h
        self.assertEqual(conn.params(tarea.SQL_BORRAR_METEOROLOGICO),
                         [(["2026-377", "2026-376", "2026-374"], True, [])])
        self.assertEqual(len(conn.params(tarea.SQL_BORRAR_24H)), 1)
        self.assertEqual(len(conn.params(tarea.SQL_BORRAR_TERMINADOS)), 1)
        [filas] = conn.params(tarea.SQL_AREA)
        # 376 (2 días) + 377 + 374 (su área termina el 25: sigue) + 24 h
        self.assertEqual([(f["tipo"], f["numero"], f["mapa"]) for f in filas],
                         [("meteorologico", 377, 1), ("meteorologico", 376, 1), ("meteorologico", 376, 2),
                          ("meteorologico", 374, 1), ("lluvia24h", None, 1)])
        f376 = filas[1]
        self.assertEqual((f376["tema"], f376["descripcion"], f376["tolerancia"]),
                         ("lluvia", "El SENAMHI informa que...", tarea.TOLERANCIA_GRADOS))
        self.assertEqual(json.loads(f376["geometrias"])[0]["type"], "MultiPolygon")
        self.assertEqual((filas[4]["titulo"], filas[4]["descripcion"], filas[4]["emision"]),
                         (tarea.TITULO_24H, tarea.DESCRIPCION_24H[2], date(2026, 9, 22)))
        self.assertEqual(filas[4]["url"], fuente.URL_AVISO_24H)
        # alertas: se borran todas las de la tarea y se vuelven a escribir desde las áreas de lluvia que
        # quedaron (SQL_LLUVIA_VIGENTE), con las estaciones de cada departamento para la cobertura
        self.assertEqual(conn.params(tarea.SQL_BORRAR_ALERTAS_AVISO), [BORRAR_TODAS])
        self.assertEqual(conn.params(tarea.SQL_LLUVIA_VIGENTE), [{"ciudades": tarea.CIUDADES_JSON, "radio": 8000}])
        self.assertEqual(conn.params(tarea.SQL_ESTACIONES_DEPTO), [None])
        [alertas] = conn.params(tarea.SQL_ALERTA_AVISO)
        self.assertEqual(_resumen_alertas(alertas), [
            ("SENAMHI lluvia 24h", "Cajamarca", "aviso", *LLUVIA_24H[7:9], 0.0, False),
            ("SENAMHI lluvia 24h", "Piura", "aviso", *LLUVIA_24H[7:9], 0.0, False),
            ("SENAMHI aviso 376", "Cajamarca", "aviso", D23, D24, 0.02, False)])
        self.assertEqual(alertas[2]["detalle"], "Lluvias de nivel amarillo el miércoles 23 set. Lluvias de ligera a "
                                                "moderada intensidad en la sierra norte y costa norte, el 23 set")
        self.assertEqual(conn.params(tarea.SQL_DEPARTAMENTOS), [])     # sin detalle de la API ni ciudades cerca
        self.assertEqual((resumen["areas"], resumen["alertas"], resumen["lluvia24h"], resumen["parciales"]),
                         (5, 3, "2026-09-22", 0))
        # los textos oficiales se pidieron una vez, con el enlace de un aviso
        self.mocks["textos"].assert_called_once_with(A377.url)
        # la lista y el de 24 h se leen con la fecha de Perú (en UTC ya es 23)
        self.mocks["tabla_avisos"].assert_called_once_with(HOY)
        self.mocks["aviso_24h"].assert_called_once_with(HOY)

    def test_lista_real_de_la_api(self):
        # La lista del 18-12-2026 (19:00 de Lima) por la tarea entera: los 10 siguen (516, 517 y 521
        # terminan hoy a las 23:59) y los textos se piden con el enlace del observatorio del 528.
        lluvia_528 = _lluvia(528, 1, 2, datetime(2026, 12, 19, 5, tzinfo=UTC), datetime(2026, 12, 20, 5, tzinfo=UTC),
                             ["Cusco", "Loreto"], titulo="LLUVIA EN LA SELVA")
        conn, resumen = self.correr(conn=_Conexion(lluvia=[lluvia_528]), lista=LISTA, areas=_por_dias, a24=[],
                                    ahora=AHORA_DIC)
        numeros = [528, 527, 526, 525, 524, 523, 522, 521, 517, 516]
        self.assertEqual((resumen["vigentes"], resumen["bajados"], resumen["fallas"]), (numeros, numeros, []))
        self.mocks["tabla_avisos"].assert_called_once_with(HOY_DIC)
        self.mocks["textos"].assert_called_once_with(f"{PAGINA}29471")
        self.assertEqual(conn.params(tarea.SQL_BORRAR_METEOROLOGICO), [([f"2026-{n}" for n in numeros], True, [])])
        [filas] = conn.params(tarea.SQL_AREA)
        self.assertEqual({f["url"] for f in filas if f["numero"] == 523}, {f"{PAGINA}29466"})
        # las áreas ya terminadas (los días pasados del 516, 517, 521...) no se escriben
        self.assertEqual(sorted({(f["numero"], f["mapa"]) for f in filas if f["numero"] in (516, 521)}),
                         [(516, 4), (521, 3)])
        [alertas] = conn.params(tarea.SQL_ALERTA_AVISO)
        self.assertEqual([(a["referencia"], a["zona"], a["nivel"], a["detalle"]) for a in alertas], [
            ("SENAMHI aviso 528", "Cusco", "aviso", "Lluvias de nivel amarillo el sábado 19 dic. Lluvias en la selva, "
                                                    "el 19 dic"),
            ("SENAMHI aviso 528", "Loreto", "aviso", "Lluvias de nivel amarillo el sábado 19 dic. Lluvias en la selva, "
                                                     "el 19 dic")])

    def test_si_la_lista_falla_no_se_borran_los_meteorologicos(self):
        with self.assertLogs(tarea.log, logging.ERROR):
            conn, resumen = self.correr(error_tabla=RuntimeError("HTTP Error 503"))
        self.assertIsNone(self.excepcion)   # el de 24 h sí respondió
        self.assertEqual(conn.params(tarea.SQL_BORRAR_METEOROLOGICO), [])
        self.mocks["areas_aviso"].assert_not_called()
        self.assertEqual(len(conn.params(tarea.SQL_BORRAR_TERMINADOS)), 1)   # lo terminado se va igual
        # las áreas del 376 se quedan en la BD, y su alerta con ellas (antes se dejaba de refrescar y
        # caducaba a las 6 h aunque el aviso siguiera en el mapa)
        [alertas] = conn.params(tarea.SQL_ALERTA_AVISO)
        self.assertEqual({a["referencia"] for a in alertas}, {"SENAMHI aviso 376", "SENAMHI lluvia 24h"})
        self.assertEqual((resumen["vigentes"], resumen["fallas"]), (None, ["tabla"]))
        self.assertEqual(resumen["avisos"], ["tabla de avisos: RuntimeError: HTTP Error 503"])

    def test_aviso_ilegible_solo_reemplaza_lo_rebajado(self):
        tabla = fuente.TablaAvisos(avisos=[A376], filas=10, problemas=["aviso 378: sin startDate legible"])
        with self.assertLogs(tarea.log, logging.WARNING):
            conn, resumen = self.correr(tabla=tabla)
        # el 378 podría seguir vigente: no se borra nada que no se haya vuelto a bajar
        self.assertEqual(conn.params(tarea.SQL_BORRAR_METEOROLOGICO), [(["2026-376"], False, [])])
        self.assertEqual(len(conn.params(tarea.SQL_ALERTA_AVISO)[0]), 3)   # las de las áreas que quedaron
        self.assertEqual(resumen["fallas"], ["tabla incompleta"])
        self.assertIn("tabla de avisos: aviso 378: sin startDate legible", resumen["avisos"])

    def test_lista_con_los_estados_cambiados_no_borra_lo_guardado(self):
        # Si SENAMHI renombra los estados, ningún aviso se lee, pero cada uno que aún no termina es
        # un problema: no se borra lo guardado (con la web vieja se borraba todo, sin fallas).
        lista = deepcopy(LISTA)
        for x in lista["data"]:
            x["status"] = {"Emitido": "Publicado", "Vigente": "En curso"}[x["status"]]
        with self.assertLogs(tarea.log, logging.WARNING):
            conn, resumen = self.correr(lista=lista, a24=[], conn=_Conexion(), ahora=AHORA_DIC)
        self.mocks["tabla_avisos"].assert_called_once_with(HOY_DIC)
        self.mocks["areas_aviso"].assert_not_called()
        self.assertEqual((resumen["vigentes"], resumen["fallas"]), ([], ["tabla incompleta"]))
        self.assertEqual(sum(a.startswith("tabla de avisos: aviso ") for a in resumen["avisos"]), 10)
        self.assertIn("tabla de avisos: aviso 528: estado desconocido 'Publicado' y termina el 2026-12-21",
                      resumen["avisos"])
        self.assertEqual(conn.params(tarea.SQL_BORRAR_METEOROLOGICO), [])

    def test_lista_vacia_no_borra_lo_guardado(self):
        with self.assertLogs(tarea.log, logging.WARNING):
            conn, resumen = self.correr(lista=_con(LISTA, data=[]), a24=[], conn=_Conexion(), ahora=AHORA_DIC)
        self.assertEqual((resumen["vigentes"], resumen["fallas"]), ([], ["tabla incompleta"]))
        self.assertTrue(any("vino vacía" in a for a in resumen["avisos"]))
        self.assertEqual(conn.params(tarea.SQL_BORRAR_METEOROLOGICO), [])

    def test_lista_sin_avisos_sin_terminar_no_borra_lo_guardado(self):
        # Hallazgo: con todos los avisos 'Finalizado', o con una respuesta vieja, la tarea borraba
        # los meteorológicos guardados (y sus alertas) con fallas=[]: SQL_BORRAR_METEOROLOGICO con
        # ([], True, []).
        finalizados = _con(LISTA, data=[{**x, "status": "Finalizado"} for x in LISTA["data"]])
        previos = [_previo(523, 1, "El SENAMHI informa que...", ahora=AHORA_DIC),
                   _previo(528, 1, "El SENAMHI informa que...", ahora=AHORA_DIC)]
        for caso, lista in (("finalizados", finalizados), ("vieja", _movida(LISTA, -6))):
            with self.assertLogs(tarea.log, logging.WARNING):
                conn, resumen = self.correr(conn=_Conexion(previos=previos), lista=lista, a24=[], ahora=AHORA_DIC)
            self.assertEqual((resumen["vigentes"], resumen["fallas"]), ([], ["tabla incompleta"]), caso)
            self.assertTrue(any(a.startswith("tabla de avisos: la lista trae 10 avisos y todos ya terminaron")
                                for a in resumen["avisos"]), caso)
            self.assertEqual(conn.params(tarea.SQL_BORRAR_METEOROLOGICO), [], caso)
        # si lo único sin terminar es un cancelado, la lista sí está entera: se borra lo guardado (el
        # cancelado, por nombre)
        cancelado = {**LISTA["data"][5], "status": "Cancelado", "cancelled": True}
        conn, resumen = self.correr(conn=_Conexion(previos=previos), lista=_con(LISTA, data=finalizados["data"] + [cancelado]),
                                    a24=[], ahora=AHORA_DIC)
        self.assertEqual((resumen["vigentes"], resumen["fallas"]), ([], []))
        self.assertEqual(conn.params(tarea.SQL_BORRAR_METEOROLOGICO), [(["2026-523"], True, [])])

    def test_fecha_de_relleno_no_tumba_la_tarea(self):
        # Hallazgo: un endDate "31/12/9999" pasaba como válido y la tarea caía (OverflowError en
        # Aviso.fin_utc) antes de escribir nada: ni el latido, ni los demás avisos, ni el de 24 h.
        lista = deepcopy(LISTA)
        lista["data"][0]["endDate"] = "31/12/9999 23:59 horas"
        with self.assertLogs(tarea.log, logging.WARNING):
            conn, resumen = self.correr(conn=_Conexion(), lista=lista, areas=_por_dias, a24=[], ahora=AHORA_DIC)
        self.assertIsNone(self.excepcion)
        self.assertEqual(resumen["fallas"], ["tabla incompleta"])
        self.assertIn("tabla de avisos: aviso 528: fechas que no son de un aviso de 2026: emitido el 17/12/2026 "
                      "16:53 horas, del 19/12/2026 00:00 horas al 31/12/9999 23:59 horas", resumen["avisos"])
        numeros = [527, 526, 525, 524, 523, 522, 521, 517, 516]
        self.assertEqual((resumen["vigentes"], resumen["bajados"]), (numeros, numeros))
        # el 528 podría seguir: no se borra nada que no se haya vuelto a bajar
        self.assertEqual(conn.params(tarea.SQL_BORRAR_METEOROLOGICO), [([f"2026-{n}" for n in numeros], False, [])])

    def test_lista_con_otra_forma_es_falla(self):
        with self.assertLogs(tarea.log, logging.ERROR):
            conn, resumen = self.correr(lista=_con(LISTA, data={"items": LISTA["data"]}), a24=[], conn=_Conexion(),
                                        ahora=AHORA_DIC)
        self.assertEqual((resumen["vigentes"], resumen["fallas"]), (None, ["tabla"]))
        self.assertIn("tabla de avisos: ValueError: La lista de avisos de SENAMHI no es una lista: dict",
                      resumen["avisos"])
        self.assertEqual(conn.params(tarea.SQL_BORRAR_METEOROLOGICO), [])

    def test_cancelado_en_la_lista_se_borra_con_sus_alertas(self):
        # El 523 guardado (hace 1 h) sale cancelado en la lista: no se baja ni se reusa, y como la
        # lista se leyó entera, sus filas y su alerta se van.
        lista = deepcopy(LISTA)
        [x523] = [x for x in lista["data"] if x["number"] == 523]
        x523.update(status="Cancelado", cancelled=True)
        conn = _Conexion(previos=[_previo(523, 1, "El SENAMHI informa que...", ahora=AHORA_DIC)])
        conn, resumen = self.correr(conn=conn, lista=lista, areas=_por_dias, a24=[], ahora=AHORA_DIC)
        self.assertNotIn(523, resumen["vigentes"] + resumen["bajados"] + resumen["reusados"])
        [(borrar, tabla_entera, conservar)] = conn.params(tarea.SQL_BORRAR_METEOROLOGICO)
        self.assertEqual((tabla_entera, conservar), (True, []))
        self.assertIn("2026-523", borrar)
        # sus alertas se van con sus áreas: se reescriben solo desde las que quedan en la BD
        self.assertEqual(conn.params(tarea.SQL_BORRAR_ALERTAS_AVISO), [BORRAR_TODAS])
        # con la lista incompleta (otro aviso ilegible) igual: que está cancelado sí se sabe
        lista["data"][0]["endDate"] = "pronto"
        conn = _Conexion(previos=[_previo(523, 1, "El SENAMHI informa que...", ahora=AHORA_DIC)])
        with self.assertLogs(tarea.log, logging.WARNING):
            conn, resumen = self.correr(conn=conn, lista=lista, areas=_por_dias, a24=[], ahora=AHORA_DIC)
        self.assertEqual(resumen["fallas"], ["tabla incompleta"])
        [(borrar, tabla_entera, conservar)] = conn.params(tarea.SQL_BORRAR_METEOROLOGICO)
        self.assertEqual((tabla_entera, conservar), (False, []))
        self.assertIn("2026-523", borrar)

    def test_actualizacion_reemplaza_al_original(self):
        # La actualización ya empezó (son las 10:00 del 23): el original no se baja ni genera alertas, y sus
        # filas y alertas se borran.
        a373 = _aviso(373, date(2026, 9, 22), date(2026, 9, 24), "PRECIPITACIONES EN LA SIERRA NORTE")
        a378 = _aviso(378, date(2026, 9, 23), date(2026, 9, 24),
                      "PRECIPITACIONES EN LA SIERRA NORTE (ACTUALIZACIÓN DEL AVISO 373)")
        lluvia_378 = _lluvia(378, 1, 3, D23, D24, ["Cajamarca"], titulo=a378.titulo)
        conn = _Conexion(previos=[_previo(373, 1)], lluvia=[lluvia_378])
        conn, resumen = self.correr(conn=conn, tabla=fuente.TablaAvisos(avisos=[a378, A376, a373], filas=10),
                                    ahora=datetime(2026, 9, 23, 15, tzinfo=UTC))
        self.assertEqual([c.args[0].numero for c in self.mocks["areas_aviso"].call_args_list], [378, 376])
        self.assertEqual(resumen["vigentes"], [378, 376])
        self.assertEqual(conn.params(tarea.SQL_BORRAR_METEOROLOGICO), [(["2026-378", "2026-376", "2026-373"], True, [])])
        self.assertEqual(conn.params(tarea.SQL_RECORTAR_ORIGINAL), [])
        [alertas] = conn.params(tarea.SQL_ALERTA_AVISO)
        self.assertEqual([(a["referencia"], a["zona"], a["nivel"]) for a in alertas],
                         [("SENAMHI aviso 378", "Cajamarca", "alerta")])
        self.assertIn("aviso 373: reemplazado por su actualización (aviso 378)", resumen["avisos"])
        self.assertEqual(resumen["fallas"], [])

    def test_actualizacion_que_empieza_otro_dia_deja_el_mapa_de_hoy(self):
        # Hallazgo (como los avisos 5, 30 y 144 de 2024): la actualización sale a las 19:48 del 22 para regir desde
        # el 23, y la tabla sigue listando el original. Antes se borraba todo el 373 y la alerta del 378 no se
        # muestra hasta su desde: Cajamarca se quedaba sin su aviso naranja hasta la medianoche. Ahora del 373 se
        # borran solo los mapas desde el 23; el del 22 se queda hasta su fin, con su alerta.
        a373 = _aviso(373, date(2026, 9, 22), date(2026, 9, 24), "PRECIPITACIONES EN LA SIERRA NORTE")
        a378 = _aviso(378, date(2026, 9, 23), date(2026, 9, 24),
                      "PRECIPITACIONES EN LA SIERRA NORTE (ACTUALIZACIÓN DEL AVISO 373)")
        d22, fin_22 = D23 - timedelta(days=1), D23 - timedelta(seconds=1)
        lluvia = [_lluvia(373, 1, 3, d22, fin_22, ["Cajamarca"], titulo=a373.titulo),     # lo que queda en la BD
                  _lluvia(378, 1, 3, D23, D24, ["Cajamarca"], titulo=a378.titulo)]
        conn = _Conexion(previos=[_previo(373, 1)], lluvia=lluvia)
        conn, resumen = self.correr(conn=conn, tabla=fuente.TablaAvisos(avisos=[a378, A376, a373], filas=10))
        self.assertEqual([c.args[0].numero for c in self.mocks["areas_aviso"].call_args_list], [378, 376])
        self.assertEqual(resumen["vigentes"], [378, 376])
        # el 373 no entra en el borrado por número (y la tabla entera no lo borra): solo sus mapas desde el 23
        self.assertEqual(conn.params(tarea.SQL_BORRAR_METEOROLOGICO), [(["2026-378", "2026-376"], True, ["2026-373"])])
        self.assertEqual(conn.params(tarea.SQL_RECORTAR_ORIGINAL), [[{"anio": 2026, "numero": 373, "desde": D23}]])
        sentencias = [s for s, _ in conn.registro]
        self.assertLess(sentencias.index(tarea.SQL_RECORTAR_ORIGINAL), sentencias.index(tarea.SQL_AREA))
        [alertas] = conn.params(tarea.SQL_ALERTA_AVISO)
        self.assertEqual([(a["referencia"], a["zona"], a["nivel"], a["desde"], a["hasta"]) for a in alertas], [
            ("SENAMHI aviso 373", "Cajamarca", "alerta", d22, fin_22),
            ("SENAMHI aviso 378", "Cajamarca", "alerta", D23, D24)])
        self.assertTrue(alertas[0]["detalle"].startswith("Lluvias de nivel naranja el martes 22 set."), alertas[0]["detalle"])
        self.assertIn("aviso 373: reemplazado por su actualización (aviso 378) desde el 23 set; hasta entonces quedan "
                      "sus mapas de antes", resumen["avisos"])
        self.assertEqual(resumen["fallas"], [])
        # si la tabla ya no lista el original (lo dio por finalizado), se borra entero
        conn, resumen = self.correr(conn=_Conexion(previos=[_previo(373, 1)], lluvia=lluvia[1:]),
                                    tabla=fuente.TablaAvisos(avisos=[a378, A376], filas=10))
        self.assertEqual(conn.params(tarea.SQL_BORRAR_METEOROLOGICO), [(["2026-378", "2026-376", "2026-373"], True, [])])
        self.assertEqual(conn.params(tarea.SQL_RECORTAR_ORIGINAL), [])
        self.assertFalse(any(a.startswith("aviso 373:") for a in resumen["avisos"]))
        # cancelado por SENAMHI, también (es lo que dice la tabla)
        cancelado = dataclasses.replace(a373, cancelado_api=True)
        conn, _ = self.correr(conn=_Conexion(previos=[_previo(373, 1)], lluvia=lluvia[1:]),
                              tabla=fuente.TablaAvisos(avisos=[a378, A376, cancelado], filas=10))
        [(borrar, tabla_entera, conservar)] = conn.params(tarea.SQL_BORRAR_METEOROLOGICO)
        self.assertEqual((set(borrar), tabla_entera, conservar), ({"2026-378", "2026-376", "2026-373"}, True, []))
        self.assertEqual(conn.params(tarea.SQL_RECORTAR_ORIGINAL), [])

    def test_si_la_actualizacion_falla_se_conserva_el_original(self):
        a373 = _aviso(373, date(2026, 9, 22), date(2026, 9, 24), "PRECIPITACIONES EN LA SIERRA NORTE")
        a378 = _aviso(378, date(2026, 9, 23), date(2026, 9, 24),
                      "PRECIPITACIONES EN LA SIERRA NORTE (ACTUALIZACIÓN DEL AVISO 373)")
        lluvia_373 = _lluvia(373, 2, 2, D23, D24, ["Cajamarca"], titulo=a373.titulo)
        conn = _Conexion(previos=[_previo(373, 1)], lluvia=[lluvia_373])
        with self.assertLogs(tarea.log, logging.WARNING):
            conn, resumen = self.correr(conn=conn, tabla=fuente.TablaAvisos(avisos=[a378, A376, a373], filas=10),
                                        areas=_por_aviso(**{"378": TimeoutError("timed out")}))
        # sin la actualización en el mapa, el original (ya guardado) se queda, con sus alertas
        self.assertEqual(conn.params(tarea.SQL_BORRAR_METEOROLOGICO), [(["2026-376"], True, ["2026-378", "2026-373"])])
        [alertas] = conn.params(tarea.SQL_ALERTA_AVISO)
        self.assertEqual([(a["referencia"], a["zona"], a["nivel"]) for a in alertas],
                         [("SENAMHI aviso 373", "Cajamarca", "aviso")])
        self.assertEqual(resumen["fallas"], ["aviso 378"])
        self.assertIn("aviso 373: se conserva hasta que se pueda bajar su actualización (aviso 378)", resumen["avisos"])

    def test_wfs_sin_poligonos_es_falla(self):
        # Hallazgo: un WFS vacío borraba los polígonos y alertas del aviso con solo una nota.
        def areas(a):
            return ([], 0) if a.numero == 376 else _por_aviso()(a)

        with self.assertLogs(tarea.log, logging.WARNING):
            conn, resumen = self.correr(areas=areas)
        self.assertEqual(conn.params(tarea.SQL_BORRAR_METEOROLOGICO),
                         [(["2026-377", "2026-374"], True, ["2026-376"])])
        # sus áreas guardadas se quedan, y su alerta con ellas
        [alertas] = conn.params(tarea.SQL_ALERTA_AVISO)
        self.assertIn("SENAMHI aviso 376", {a["referencia"] for a in alertas})
        self.assertEqual(resumen["fallas"], ["aviso 376"])
        self.assertEqual(resumen["bajados"], [377, 374])
        self.assertIn("aviso 376: ValueError: el WFS no trae polígonos", resumen["avisos"])

    def test_alertas_de_avisos_terminados_se_borran_aunque_la_fuente_caiga(self):
        # El 376 y el de 24 h terminaron (ya no hay áreas de lluvia sin terminar) mientras la
        # lista y el WFS de 24 h están caídos: sus alertas se borran igual, sin esperar 6 h.
        with self.assertLogs(tarea.log, logging.ERROR):
            conn, resumen = self.correr(error_tabla=OSError("503"), error_24h=OSError("timed out"),
                                        conn=_Conexion(lluvia=[]))
        self.assertEqual(conn.params(tarea.SQL_BORRAR_ALERTAS_AVISO), [BORRAR_TODAS])   # 19:48: el de ayer ya terminó
        self.assertEqual((conn.params(tarea.SQL_ALERTA_AVISO), conn.params(tarea.SQL_ESTACIONES_DEPTO)), ([], []))
        self.assertEqual(resumen["alertas"], 0)

    def test_dias_que_aun_no_empiezan_tambien(self):
        # Sin ventana de 48 h: el 25 (que empieza en 2 días) se escribe ya, con su desde; alerta_actual
        # lo muestra cuando empieza. Cada día dice su nivel; el texto general, la vigencia del aviso.
        tres_dias = [_lluvia(376, 1, 2, D23, D24, ["Cajamarca"]), _lluvia(376, 3, 3, D25, D26, ["Cajamarca"]),
                     _lluvia(374, 3, 2, D25, D26, ["Lima"], titulo="LLOVIZNA EN LA COSTA")]
        conn, resumen = self.correr(conn=_Conexion(lluvia=tres_dias))
        [alertas] = conn.params(tarea.SQL_ALERTA_AVISO)
        self.assertEqual([(a["referencia"], a["zona"], a["nivel"], a["desde"], a["detalle"]) for a in alertas], [
            ("SENAMHI aviso 374", "Lima", "aviso", D25, "Llovizna de nivel amarillo el viernes 25 set. Llovizna en la "
                                                       "costa, el 25 set"),
            ("SENAMHI aviso 376", "Cajamarca", "aviso", D23, "Lluvias de nivel amarillo el miércoles 23 set. Lluvias en "
                                                             "la sierra norte y costa norte, del 23 al 25 set"),
            ("SENAMHI aviso 376", "Cajamarca", "alerta", D25, "Lluvias de nivel naranja el viernes 25 set. Lluvias en la "
                                                              "sierra norte y costa norte, del 23 al 25 set")])
        self.assertEqual(resumen["alertas"], 3)

    def test_fallas_parciales_van_al_latido_sin_ser_fallas(self):
        notas = ["textos oficiales: 2 de 9 detalles de otros avisos no se leyeron (ids 29470, 29469; el primero: "
                 "TimeoutError: timed out); sus textos quedan para otra corrida",
                 "aviso 377: sin el detalle de la API (ConnectionError: no se pide); se pidió un mapa por día de "
                 "vigencia y sus departamentos salen de las estaciones"]
        conn, resumen = self.correr(parciales=notas)
        self.assertIsNone(self.excepcion)
        self.assertEqual((resumen["fallas"], resumen["parciales"]), ([], 2))
        self.assertEqual(resumen["avisos"][-2:], notas)
        self.mocks["parciales"].assert_called_once_with()
        self.assertEqual(list(resumen), ["vigentes", "bajados", "reusados", "areas", "lluvia24h", "alertas", "parciales",
                                         "lectura", "fallas", "avisos"])

    def test_departamentos_que_nombra_la_api_se_guardan(self):
        # el 376 se baja con su detalle: el mapa 1 nombra CAJAMARCA y PIURA. En la BD (después del insert)
        # el amarillo tiene Cajamarca y Lambayeque por sus estaciones, y el naranja Cajamarca: Lambayeque se
        # cae (se anota), Piura va al amarillo; el naranja no cambia y no se actualiza
        def areas(a):
            if a.numero != 376:
                return _por_aviso()(a)
            return [dataclasses.replace(_area(376, 1, nivel=n), departamentos_api=("CAJAMARCA", "PIURA")) for n in (2, 3)], 0

        lluvia = [_lluvia(376, 1, 2, departamentos=["Cajamarca", "Lambayeque"],
                          estaciones={"Cajamarca": ["c1"], "Lambayeque": ["l1"]}),
                  _lluvia(376, 1, 3, departamentos=["Cajamarca"], estaciones={"Cajamarca": ["c2"]})]
        conn, resumen = self.correr(conn=_Conexion(lluvia=lluvia), areas=areas, a24=[])
        self.assertEqual(conn.params(tarea.SQL_DEPARTAMENTOS), [[
            {"tipo": "meteorologico", "anio": 2026, "numero": 376, "mapa": 1, "nivel": 2,
             "departamentos": ["Cajamarca", "Piura"]}]])
        self.assertIn("aviso 376 mapa 1: el detalle de SENAMHI no nombra Lambayeque en ese mapa; no se le asigna el área "
                      "de nivel 2 (la tocan sus estaciones o su ciudad)", resumen["avisos"])
        self.assertEqual(resumen["fallas"], [])
        [alertas] = conn.params(tarea.SQL_ALERTA_AVISO)
        self.assertEqual([(a["zona"], a["nivel"], a["cobertura"]) for a in alertas],
                         [("Cajamarca", "aviso", 0.02), ("Piura", "aviso", 0.0), ("Cajamarca", "alerta", 0.01)])
        # el update va antes que las alertas, en la misma transacción
        sentencias = [x for x, _ in conn.registro]
        self.assertLess(sentencias.index(tarea.SQL_DEPARTAMENTOS), sentencias.index(tarea.SQL_BORRAR_ALERTAS_AVISO))
        self.assertLess(sentencias.index(tarea.SQL_BORRAR_ALERTAS_AVISO), sentencias.index(tarea.SQL_ALERTA_AVISO))

    def test_candado_al_abrir_la_escritura(self):
        conn, _ = self.correr()
        sentencias = [s for s, _ in conn.registro]
        self.assertEqual(sentencias[:4], [tarea.SQL_HAY_TABLA, tarea.SQL_PREVIOS, tarea.SQL_CANDADO,
                                          tarea.SQL_BORRAR_TERMINADOS])
        self.assertEqual(sentencias.count(tarea.SQL_CANDADO), 1)
        # de transacción: se suelta solo al commit o al rollback
        self.assertEqual(tarea.SQL_CANDADO, "select pg_advisory_xact_lock(hashtext('avisos'))")

    def test_departamento_por_cercania_solo_a_menos_de_0_1_grados(self):
        # Hallazgo: el respaldo "estación más cercana" no tenía límite y un polígono mar
        # adentro quedaba en Piura. El límite va en la subconsulta del respaldo.
        respaldo = re.search(r"\(select array\[e\.departamento\].*?limit 1\)", tarea.SQL_AREA, re.S)
        self.assertIsNotNone(respaldo)
        self.assertIn("st_dwithin(e.geom, g.geom, 0.1)", respaldo.group(0))

    def test_si_falla_el_wfs_de_un_aviso_se_conserva_lo_suyo(self):
        with self.assertLogs(tarea.log, logging.WARNING):
            conn, resumen = self.correr(areas=_por_aviso(**{"376": TimeoutError("timed out")}))
        self.assertEqual(conn.params(tarea.SQL_BORRAR_METEOROLOGICO),
                         [(["2026-377", "2026-374"], True, ["2026-376"])])
        [filas] = conn.params(tarea.SQL_AREA)
        self.assertNotIn(376, [f["numero"] for f in filas])
        # sus áreas guardadas se quedan (SQL_LLUVIA_VIGENTE las trae) y su alerta se vuelve a escribir
        [alertas] = conn.params(tarea.SQL_ALERTA_AVISO)
        self.assertIn("SENAMHI aviso 376", {a["referencia"] for a in alertas})
        self.assertEqual(resumen["fallas"], ["aviso 376"])
        self.assertIn("aviso 376: TimeoutError: timed out", resumen["avisos"])

    def test_aviso_guardado_hace_poco_no_se_vuelve_a_bajar(self):
        previos = [_previo(376, 2, "El SENAMHI informa que..."), _previo(377, 7)]
        conn = _Conexion(previos=previos, lluvia=[LLUVIA_376])
        conn, resumen = self.correr(conn=conn)
        self.assertEqual([c.args[0].numero for c in self.mocks["areas_aviso"].call_args_list], [377, 374])
        self.assertEqual((resumen["bajados"], resumen["reusados"]), ([377, 374], [376]))
        self.assertEqual(conn.params(tarea.SQL_BORRAR_METEOROLOGICO),
                         [(["2026-377", "2026-374"], True, ["2026-376"])])
        # el reusado sigue generando su alerta (sus polígonos están en la BD)
        [alertas] = conn.params(tarea.SQL_ALERTA_AVISO)
        self.assertEqual([a["referencia"] for a in alertas], ["SENAMHI aviso 376"])

    def test_parrafo_caido_no_es_falla(self):
        @contextmanager
        def falso_conectar():
            yield conn

        conn = _Conexion()
        tabla = fuente.TablaAvisos(avisos=[A376], filas=1)
        with mock.patch.object(tarea, "conectar", falso_conectar), \
             mock.patch.multiple(fuente, tabla_avisos=mock.Mock(return_value=tabla),
                                 areas_aviso=mock.Mock(side_effect=_por_aviso()),
                                 aviso_24h=mock.Mock(return_value=[]),
                                 textos=mock.Mock(side_effect=OSError("red"))), \
             self.assertLogs(tarea.log, logging.WARNING):
            resumen = tarea.actualizar(ahora=AHORA)
        self.assertEqual(resumen["fallas"], [])
        self.assertEqual(resumen["avisos"], ["textos oficiales: OSError: red"])
        [filas] = conn.params(tarea.SQL_AREA)
        self.assertEqual({f["descripcion"] for f in filas}, {None})
        # sin párrafo general: gota (el rayo no se inventa), sin lectura y anotado para reintentar
        self.assertEqual({(f["icono"], f["lectura"], f["texto_dia"]) for f in filas}, {("gota", None, None)})
        self.assertEqual(resumen["lectura"]["sin_general"], [376])

    def test_aviso_24h_desactualizado(self):
        viejo = [_area(None, tipo="lluvia24h", inicio=datetime(2026, 9, 21, 18, tzinfo=UTC),
                       fin=datetime(2026, 9, 22, 18, tzinfo=UTC))]
        conn, resumen = self.correr(a24=viejo, conn=_Conexion())
        self.assertEqual(len(conn.params(tarea.SQL_BORRAR_24H)), 1)   # respondió: el viejo se va
        self.assertIsNone(resumen["lluvia24h"])
        self.assertIn("lluvia 24 h: el último aviso publicado (del 2026-09-21) ya terminó", resumen["avisos"])

    def test_aviso_24h_que_sale_antes_de_empezar(self):
        # Hallazgo: el aviso de 24 h del 23 (de 13:00 a 13:00) sale a las 11:00, cuando aún rige el del 22. La capa
        # trae solo el último y la clave de aviso_senamhi no deja guardar los dos, así que el del 22 se va del mapa.
        # Antes se iban también sus alertas, y las del 23 no se muestran hasta las 13:00: Piura se quedaba dos horas
        # sin su aviso de 24 h (falsa calma). Ahora las del 22 siguen hasta su fin, que es el inicio del nuevo.
        nuevo = [_area(None, tipo="lluvia24h", inicio=TRECE_23, fin=TRECE_23 + timedelta(days=1))]
        lluvia = [LLUVIA_376, _lluvia(None, 1, 2, TRECE_23, TRECE_23 + timedelta(days=1), ["Cajamarca"],
                                      titulo=tarea.TITULO_24H, tipo="lluvia24h")]
        del_22 = {"referencia": tarea.REF_24H, "zona": "Piura", "nivel": "alerta",
                  "desde": TRECE_23 - timedelta(days=1), "hasta": TRECE_23}
        sin_hasta = {"referencia": tarea.REF_24H, "zona": "Tumbes", "nivel": "aviso", "desde": None, "hasta": None}
        del_376 = {"referencia": "SENAMHI aviso 376", "zona": "Cajamarca", "nivel": "aviso", "desde": D23, "hasta": D24}
        conn = _Conexion(lluvia=lluvia, alertas=[del_22, sin_hasta, del_376])
        conn, resumen = self.correr(conn=conn, a24=nuevo, ahora=ONCE_23)
        self.assertEqual(len(conn.params(tarea.SQL_BORRAR_24H)), 1)       # el del 22 sale del mapa...
        self.assertEqual(conn.params(tarea.SQL_BORRAR_ALERTAS_AVISO),
                         [{"ref_24h": tarea.REF_24H, "conservar_24h": TRECE_23}])
        # ...pero su alerta sigue hasta las 13:00; la del nuevo vale desde esa hora; lo demás se reescribe, y la que
        # escribió el código viejo (sin hasta) se va
        self.assertEqual([(a["referencia"], a["zona"], a["desde"], a["hasta"]) for a in conn.alertas], [
            (tarea.REF_24H, "Piura", TRECE_23 - timedelta(days=1), TRECE_23),
            (tarea.REF_24H, "Cajamarca", TRECE_23, TRECE_23 + timedelta(days=1)),
            ("SENAMHI aviso 376", "Cajamarca", D23, D24)])
        self.assertIn("lluvia 24 h: el aviso nuevo empieza a las 13:00 del 23 set; las alertas del anterior siguen "
                      "hasta esa hora", resumen["avisos"])
        self.assertEqual(resumen["fallas"], [])
        # otra corrida antes de las 13:00 (el nuevo pudo corregirse): sus alertas se reescriben, las del 22 siguen
        conn, _ = self.correr(conn=conn, a24=nuevo, ahora=DOCE_23)
        self.assertEqual([(a["referencia"], a["zona"]) for a in conn.alertas],
                         [(tarea.REF_24H, "Piura"), (tarea.REF_24H, "Cajamarca"), ("SENAMHI aviso 376", "Cajamarca")])
        # pasadas las 13:00 el nuevo es el que rige: las del 22 (ya terminadas) se borran
        conn, resumen = self.correr(conn=conn, a24=nuevo, ahora=CATORCE_23)
        self.assertEqual(conn.params(tarea.SQL_BORRAR_ALERTAS_AVISO), [BORRAR_TODAS])
        self.assertEqual([(a["referencia"], a["zona"]) for a in conn.alertas],
                         [(tarea.REF_24H, "Cajamarca"), ("SENAMHI aviso 376", "Cajamarca")])
        self.assertFalse(any(a.startswith("lluvia 24 h:") for a in resumen["avisos"]))
        # con el WFS de 24 h caído antes de las 13:00 vale lo guardado: el nuevo, que aún no empieza
        conn = _Conexion(lluvia=lluvia, alertas=[del_22])
        with self.assertLogs(tarea.log, logging.WARNING):
            conn, resumen = self.correr(conn=conn, error_24h=OSError("timed out"), ahora=ONCE_23)
        self.assertEqual(conn.params(tarea.SQL_BORRAR_24H), [])
        self.assertEqual(conn.params(tarea.SQL_BORRAR_ALERTAS_AVISO),
                         [{"ref_24h": tarea.REF_24H, "conservar_24h": TRECE_23}])
        self.assertIn((tarea.REF_24H, "Piura"), [(a["referencia"], a["zona"]) for a in conn.alertas])
        self.assertEqual(resumen["fallas"], ["lluvia24h"])

    def test_aviso_24h_sin_zonas_antes_de_empezar(self):
        # el aviso del 23 sale a las 11:00 sin zonas: no hay nada nuevo guardado, pero hasta las 13:00 rige el del 22
        del_22 = {"referencia": tarea.REF_24H, "zona": "Piura", "nivel": "alerta",
                  "desde": TRECE_23 - timedelta(days=1), "hasta": TRECE_23}
        conn = _Conexion(lluvia=[LLUVIA_376], alertas=[del_22])
        conn, resumen = self.correr(conn=conn, a24=[], ahora=ONCE_23)
        self.assertEqual(len(conn.params(tarea.SQL_BORRAR_24H)), 1)
        self.assertEqual(conn.params(tarea.SQL_BORRAR_ALERTAS_AVISO),
                         [{"ref_24h": tarea.REF_24H, "conservar_24h": TRECE_23}])
        self.assertEqual([(a["referencia"], a["zona"]) for a in conn.alertas],
                         [(tarea.REF_24H, "Piura"), ("SENAMHI aviso 376", "Cajamarca")])
        self.assertIsNone(resumen["lluvia24h"])
        # a las 14:00 ya terminó: se borra
        conn, _ = self.correr(conn=conn, a24=[], ahora=CATORCE_23)
        self.assertEqual([(a["referencia"], a["zona"]) for a in conn.alertas], [("SENAMHI aviso 376", "Cajamarca")])

    def test_si_falla_el_24h_se_conserva(self):
        with self.assertLogs(tarea.log, logging.WARNING):
            conn, resumen = self.correr(error_24h=OSError("timed out"))
        self.assertEqual(conn.params(tarea.SQL_BORRAR_24H), [])
        # sus áreas se quedan, y sus alertas con ellas
        [alertas] = conn.params(tarea.SQL_ALERTA_AVISO)
        self.assertIn("SENAMHI lluvia 24h", {a["referencia"] for a in alertas})
        self.assertEqual(resumen["fallas"], ["lluvia24h"])

    def test_migracion_pendiente_no_consulta_ni_escribe(self):
        with self.assertLogs(tarea.log, logging.WARNING):
            conn, resumen = self.correr(conn=_Conexion(hay_tabla=False))
        self.assertIsNone(self.excepcion)
        for nombre in ("tabla_avisos", "areas_aviso", "aviso_24h", "textos"):
            self.mocks[nombre].assert_not_called()
        self.assertEqual([s for s, _ in conn.registro], [tarea.SQL_HAY_TABLA, SQL_LATIDO])
        self.assertEqual((resumen["fallas"], resumen["avisos"]), (["migracion"], [tarea.AVISO_SIN_TABLA]))

    def test_si_fallan_lista_y_24h_el_latido_lo_dice_y_la_tarea_falla(self):
        with self.assertLogs(tarea.log, logging.ERROR):
            conn, resumen = self.correr(error_tabla=OSError("a"), error_24h=OSError("b"), conn=_Conexion())
        self.assertIsInstance(self.excepcion, RuntimeError)
        self.assertEqual(resumen["fallas"], ["tabla", "lluvia24h"])
        self.assertEqual(conn.params(tarea.SQL_BORRAR_METEOROLOGICO) + conn.params(tarea.SQL_BORRAR_24H), [])
        self.assertEqual(conn.params(tarea.SQL_ALERTA_AVISO), [])

    # --- íconos y textos oficiales ---------------------------------------------------------
    def test_filas_con_icono_lectura_y_texto_del_dia(self):
        conn, resumen = self.correr(tabla=fuente.TablaAvisos(avisos=[A375, A376], filas=10),
                                    areas=_por_mapa(**{"375": 3, "376": 2}), textos=TEXTOS)
        [filas] = conn.params(tarea.SQL_AREA)
        por_clave = {(f["tipo"], f["numero"], f["mapa"]): f for f in filas}
        f376 = por_clave[("meteorologico", 376, 2)]
        self.assertEqual((f376["icono"], f376["texto_dia"]), ("gota", DIAS_376[2]))
        self.assertEqual(json.loads(f376["lectura"])["montos"][2]["lugar"], "Sierra norte")
        self.assertIsNone(por_clave[("meteorologico", 375, 2)]["texto_dia"])
        self.assertEqual(por_clave[("lluvia24h", None, 1)]["icono"], "gota")
        self.assertEqual(resumen["lectura"], {"iconos": {"376": "gota", "24h": "gota"},
                                              "fecha_no_coincide": ["aviso 375 mapa 2"],
                                              "mm_literal": [], "sin_general": []})
        self.mocks["textos"].assert_called_once_with(A375.url)

    def test_lluvia_guardada_sin_icono_se_vuelve_a_bajar(self):
        # guardado hace 1 h, pero sin ícono (antes de la migración de íconos): se completa
        conn = _Conexion(previos=[_previo(376, 1, GENERAL_376, DIAS_376, incompleto=True)], lluvia=[LLUVIA_376])
        conn, resumen = self.correr(conn=conn, tabla=fuente.TablaAvisos(avisos=[A376], filas=10),
                                    areas=_por_mapa(**{"376": 2}))
        self.assertEqual((resumen["bajados"], resumen["reusados"]), ([376], []))
        self.mocks["textos"].assert_not_called()   # ya tenía el general y los dos días
        [filas] = conn.params(tarea.SQL_AREA)
        self.assertEqual([(f["mapa"], f["icono"], f["texto_dia"]) for f in filas if f["numero"] == 376],
                         [(1, "gota", DIAS_376[1]), (2, "gota", DIAS_376[2])])
        # completo y reciente: se reusa
        conn = _Conexion(previos=[_previo(376, 1, GENERAL_376, DIAS_376)], lluvia=[LLUVIA_376])
        _, resumen = self.correr(conn=conn, tabla=fuente.TablaAvisos(avisos=[A376], filas=10))
        self.assertEqual((resumen["bajados"], resumen["reusados"]), ([], [376]))
        # reciente, con ícono (gota) pero sin su párrafo general (no vino en el detalle): también
        # se reusa; no se pide el WFS ni el detalle en cada corrida, se reintenta a las REFRESCO_HORAS
        conn = _Conexion(previos=[_previo(376, 1)], lluvia=[LLUVIA_376])
        _, resumen = self.correr(conn=conn, tabla=fuente.TablaAvisos(avisos=[A376], filas=10))
        self.assertEqual((resumen["bajados"], resumen["reusados"]), ([], [376]))
        self.mocks["textos"].assert_not_called()
        self.mocks["areas_aviso"].assert_not_called()

    def test_con_los_textos_caidos_se_usan_los_guardados(self):
        # el 376 se vuelve a bajar (7 h) con sus textos guardados; al 377 le falta el suyo y la API cae
        conn = _Conexion(previos=[_previo(376, 7, GENERAL_376, DIAS_376)], lluvia=[LLUVIA_376])
        with self.assertLogs(tarea.log, logging.WARNING):
            conn, resumen = self.correr(conn=conn, tabla=fuente.TablaAvisos(avisos=[A377, A376], filas=10),
                                        areas=_por_mapa(**{"376": 2}), textos=OSError("timed out"))
        self.mocks["textos"].assert_called_once_with(A377.url)
        self.assertEqual(resumen["fallas"], [])
        self.assertIn("textos oficiales: OSError: timed out", resumen["avisos"])
        [filas] = conn.params(tarea.SQL_AREA)
        f376 = [f for f in filas if f["numero"] == 376]
        self.assertEqual([(f["descripcion"], f["texto_dia"]) for f in f376],
                         [(GENERAL_376, DIAS_376[1]), (GENERAL_376, DIAS_376[2])])
        self.assertEqual({json.loads(f["lectura"])["fenomeno"] for f in f376}, {"lluvia"})

    def test_los_textos_se_piden_solo_si_falta_uno(self):
        tabla = fuente.TablaAvisos(avisos=[A376], filas=10)
        # guardado hace 7 h con el general y los dos días: se re-bajan los polígonos, no los textos
        conn = _Conexion(previos=[_previo(376, 7, GENERAL_376, DIAS_376)], lluvia=[LLUVIA_376])
        self.correr(conn=conn, tabla=tabla, areas=_por_mapa(**{"376": 2}))
        self.mocks["textos"].assert_not_called()
        # le falta el día 2: se piden, y se suman a lo guardado
        conn = _Conexion(previos=[_previo(376, 7, GENERAL_376, {1: DIAS_376[1]})], lluvia=[LLUVIA_376])
        conn, _ = self.correr(conn=conn, tabla=tabla, areas=_por_mapa(**{"376": 2}),
                              textos={(2026, 376): fuente.TextoAviso(None, {2: DIAS_376[2]})})
        self.mocks["textos"].assert_called_once_with(A376.url)
        [filas] = conn.params(tarea.SQL_AREA)
        self.assertEqual([(f["descripcion"], f["texto_dia"]) for f in filas if f["numero"] == 376],
                         [(GENERAL_376, DIAS_376[1]), (GENERAL_376, DIAS_376[2])])
        # un aviso que no es de lluvia no pide los textos por sus días
        conn = _Conexion(previos=[_previo(377, 7, "El SENAMHI informa que...")])
        self.correr(conn=conn, tabla=fuente.TablaAvisos(avisos=[A377], filas=10))
        self.mocks["textos"].assert_not_called()

    def test_sin_la_migracion_de_iconos_se_guardan_sin_iconos(self):
        conn = _Conexion(previos=[_previo(376, 1, GENERAL_376, incompleto=True)], lluvia=[LLUVIA_376],
                         hay_columnas=False)
        with self.assertLogs(tarea.log, logging.WARNING):
            conn, resumen = self.correr(conn=conn)
        sentencias = [s for s, _ in conn.registro]
        self.assertEqual(sentencias[:2], [tarea.SQL_HAY_TABLA, tarea.SQL_PREVIOS_V1])
        self.assertNotIn(tarea.SQL_AREA, sentencias)
        [filas] = conn.params(tarea.SQL_AREA_V1)
        self.assertEqual([f["numero"] for f in filas], [377, 374, None])   # el 376 (reciente) se reusa
        self.assertEqual(resumen["reusados"], [376])
        self.assertEqual((resumen["fallas"], resumen["avisos"][0], resumen["lectura"]),
                         ([], tarea.AVISO_SIN_ICONOS, None))
        self.assertEqual(len(conn.params(tarea.SQL_ALERTA_AVISO)), 1)   # las alertas siguen

    def test_sql_de_las_alertas(self):
        # todas las de la tarea (tipo 'aviso', 'SENAMHI ...') se borran y se vuelven a escribir en cada corrida, salvo
        # las de 24 h del aviso anterior que siguen en curso (conservar_24h); null (o hasta null) no conserva nada
        self.assertEqual(tarea.SQL_BORRAR_ALERTAS_AVISO,
                         "delete from alerta where tipo = 'aviso' and starts_with(referencia, 'SENAMHI ') "
                         "and not coalesce(referencia = %(ref_24h)s and hasta > now() and hasta <= "
                         "%(conservar_24h)s::timestamptz, false)")
        # el original de una actualización que empieza otro día: solo sus mapas que terminan después de ese inicio
        self.assertEqual(tarea.SQL_RECORTAR_ORIGINAL,
                         "delete from aviso_senamhi where tipo = 'meteorologico' and anio = %(anio)s::int "
                         "and numero = %(numero)s::int and fin > %(desde)s::timestamptz")
        self.assertIn("insert into alerta (tipo, referencia, zona, nivel, detalle, valor, umbral, desde, hasta, cobertura, "
                      "en_capital) values ('aviso', %(referencia)s, %(zona)s, %(nivel)s, %(detalle)s, null, null, "
                      "%(desde)s, %(hasta)s, %(cobertura)s, %(en_capital)s)", tarea.SQL_ALERTA_AVISO)
        sql = " ".join(tarea.SQL_LLUVIA_VIGENTE.split())
        self.assertIn("where s.tema = 'lluvia' and s.fin > now()", sql)       # lo mismo que muestra aviso_vigente
        # las estaciones dentro: las mismas que dan aviso_senamhi.departamentos (cualquier estación con departamento)
        self.assertIn("where e.departamento is not null and st_intersects(s.geom, e.geom) group by e.departamento", sql)
        self.assertIn("where departamento is not null and geom is not null group by departamento",
                      tarea.SQL_ESTACIONES_DEPTO)
        self.assertIn("st_dwithin(s.geom::geography, c.p::geography, %(radio)s::float8)", sql)
        self.assertIn("s.geom && st_expand(c.p, 0.1)", sql)    # 0,1° > 8 km: solo descarta lo lejano
        _, lat, lon = tarea.CIUDAD_REFERENCIA["Callao"]
        self.assertEqual(json.loads(tarea.CIUDADES_JSON)["Callao"], [lon, lat])     # lon primero, como st_makepoint
        self.assertEqual(set(json.loads(tarea.CIUDADES_JSON)), set(tarea.CIUDAD_REFERENCIA))
        self.assertEqual((tarea.RADIO_CAPITAL_M, tarea.RADIO_CALLAO_M), (2000, 8000))
        self.assertIn("numero is not distinct from %(numero)s::int", tarea.SQL_DEPARTAMENTOS)   # 24 h: numero null

    def test_hay_tabla_pregunta_por_las_columnas_nuevas(self):
        self.assertIn("to_regclass('public.aviso_senamhi')", tarea.SQL_HAY_TABLA)
        self.assertIn("column_name = 'anclas'", tarea.SQL_HAY_TABLA)
        # incompleto = sin ícono (anterior a la migración), no sin lectura: un aviso cuyo párrafo
        # no vino tiene ícono (gota) y no se vuelve a pedir al WFS en cada corrida
        self.assertIn("bool_or(tema = 'lluvia' and icono is null)", tarea.SQL_PREVIOS)


if __name__ == "__main__":
    unittest.main()
