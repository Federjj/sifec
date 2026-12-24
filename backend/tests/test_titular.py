"""
Tarea 'titular' (backend/ingesta/titular.py): los insumos que calcula Python, el respaldo
determinista, el pedido al modelo (armado igual que en producción, con la llamada HTTP
simulada), la validación de lo que responde y la corrida completa con la BD simulada. Sin red
ni psycopg: solo librería estándar.
"""
import io
import json
import logging
import re
import time
import types
import unittest
import urllib.error
from contextlib import contextmanager
from datetime import date, datetime, timedelta, timezone
from unittest import mock

from backend.connectors.senamhi_avisos_hidro import FilaAviso
from backend.ingesta import push
from backend.ingesta import rios as tarea_rios
from backend.ingesta import titular as tarea
from backend.ingesta.guardar import DETALLE_COMUNIDAD, DETALLE_UN_TELEFONO, SQL_LATIDO

AHORA = datetime(2026, 10, 14, 12, 0, tzinfo=timezone.utc)      # 07:00 del 14-10 en Lima
TS = datetime(2026, 10, 14, 11, 30, tzinfo=timezone.utc)        # 06:30 en Lima
HOY = date(2026, 10, 14)
MODELO = "claude-haiku-4-5-20251001"

AVISO = {"tipo": "aviso", "referencia": "SENAMHI aviso 377", "zona": "Cajamarca", "nivel": "alerta",
         "detalle": "Lluvias de moderada a fuerte intensidad en la sierra norte del 14 al 16 de octubre",
         "valor": None, "umbral": None, "ventana_h": None, "ts": TS}
AVISO_AMARILLO = {**AVISO, "referencia": "SENAMHI aviso 380", "nivel": "aviso", "detalle": "Lluvias ligeras en la sierra"}
CAUDAL_ALERTA = {"tipo": "caudal", "referencia": "Chilete (Jequetepeque)", "zona": "Cajamarca", "nivel": "alerta",
                 "detalle": "Caudal 80 m³/s, subiendo (nivel de alerta de ANA: 70 m³/s)", "valor": 80.0, "umbral": 70.0,
                 "ventana_h": None, "ts": TS}
LLUVIA = {"tipo": "lluvia", "referencia": "CHOTA GORE@-6.55405,-78.67588", "zona": "Cajamarca", "nivel": "aviso",
          "detalle": "En Chota GORE llovió 12.4 mm en la hora que terminó a las 06:00 (referencia de SENAMHI: 10 mm)",
          "valor": 12.4, "umbral": 10.0, "ventana_h": 1, "ts": TS}
# vaciante de ANA (umbral_emergencia < umbral_alerta): el Nanay en emergencia por lo BAJO que está
NIVEL_BAJO = {"tipo": "nivel_bajo", "referencia": "Santa María de Nanay (Nanay)", "zona": "Loreto", "nivel": "emergencia",
              "detalle": "Río bajo (vaciante): nivel 122.42 m.s.n.m, bajando", "valor": 122.42, "umbral": 122.5,
              "ventana_h": None, "ts": TS}
AVISO_LORETO = {**AVISO_AMARILLO, "zona": "Loreto", "referencia": "SENAMHI lluvia 24h"}


def _caudal(estacion, rio, depto, valor, ua, ue, unidad="m³/s", hora="06:00"):
    return {"estacion": estacion, "rio": rio, "departamento": depto, "fecha": HOY, "hora": hora, "valor": valor,
            "unidad": unidad, "umbral_alerta": ua, "umbral_emergencia": ue, "tendencia": "Estable", "estado": None}


def _lluvia(nombre, depto, pp_1h, umbral_1h=10.0, pp_6h=0.0, umbral_6h=40.0):
    return {"nombre": nombre, "departamento": depto, "pp_1h": pp_1h, "umbral_1h": umbral_1h, "pp_6h": pp_6h,
            "umbral_6h": umbral_6h, "medido_en": TS}


CAUDALES = [
    _caudal("Chilete", "Jequetepeque", "CAJAMARCA", 80.0, 70.0, 120.0),
    _caudal("Mashcón", "Mashcon", "Cajamarca", 0.13, 1.5, 2.0, unidad="m", hora="05:00"),
    _caudal("Tambogrande", "Piura", "PIURA", 25.0, 400.0, 600.0),
]
LLUVIA_ESTACIONES = [
    _lluvia("CHOTA GORE", "CAJAMARCA", 12.4),
    _lluvia("WEBERBAUER", "Cajamarca", 0.0),
    _lluvia("MIRAFLORES", "PIURA", 0.0),
]
AVISOS = [{"id": 1, "tipo": "meteorologico", "numero": 377, "nivel": 3, "titulo": "Lluvias en la sierra", "tema": "lluvia",
           "inicio": TS, "fin": datetime(2026, 10, 16, 5, 0, tzinfo=timezone.utc), "en_curso": True,
           "departamentos": ["Cajamarca"], "ts_captura": TS}]
ENFEN = {"anio": 2026, "numero": 17, "extraordinario": False, "fecha": date(2026, 10, 9),
         "estado": "Alerta de El Niño Costero", "proximo": date(2026, 10, 23)}
ENFEN_NO_ACTIVO = {**ENFEN, "estado": "No activo"}
# lectura_caudal de los últimos 14 días: la lectura con nivel de alerta más nueva por departamento
ANA = [{"departamento": "CAJAMARCA", "ultima": "2026-10-14 06:00", "captura": TS},
       {"departamento": "PIURA", "ultima": "2026-10-14 06:00", "captura": TS}]
LATIDOS = [{"servicio": s, "ts": TS, "resumen": {"fallas": []}} for s in ("ingesta", "avisos", "rios", "lluvia_nacional")]
RIOS = [{"id": "mashcon", "nombre": "Río Mashcón", "departamento": "Cajamarca", "estacion_ana": "Mashcón",
         "rio_ana": "Mashcon",
         "avisos_lluvia": [{"id": 1, "numero": 377, "nivel": 3, "en_curso": True}],
         "lluvia_cuenca": [{"nombre": "WEBERBAUER", "pp_1h": 0.0, "umbral_1h": 10.0, "pp_6h": 0.0, "umbral_6h": 40.0}],
         "avisos_hidro": []}]


def _crudo(alertas=(AVISO, CAUDAL_ALERTA, LLUVIA), caudales=CAUDALES, lluvia=LLUVIA_ESTACIONES, avisos=AVISOS,
           rios=RIOS, enfen=ENFEN, previos=None, ana=ANA, latidos=LATIDOS, hidro=None, proximas=()):
    return {"alertas": [dict(a) for a in alertas], "caudales": [dict(c) for c in caudales],
            "lluvia": [dict(e) for e in lluvia], "avisos": [dict(a) for a in avisos], "rios": [dict(r) for r in rios],
            "enfen": dict(enfen) if enfen else None, "previos": dict(previos or {}),
            "ana": [dict(f) for f in ana] if ana is not None else None,
            "latidos": [dict(l) for l in latidos] if latidos is not None else None,
            "hidro": [dict(h) for h in hidro] if hidro is not None else None,
            "proximas": [dict(p) for p in proximas], "leido_en": AHORA}


def _insumos(depto="Cajamarca", **kw):
    i = tarea.armar_insumos(depto, _crudo(**kw), AHORA)
    return {**i, "huella": tarea.huella(i)}


def _estado():
    return {"inicio": time.monotonic(), "fallas_seguidas": 0, "descartados": [], "avisos": []}


# ---------------------------------------------------------------------------------------
# API simulada: lo que recibe y lo que devuelve
# ---------------------------------------------------------------------------------------
class _Respuesta:
    def __init__(self, cuerpo: dict):
        self.cuerpo = json.dumps(cuerpo).encode("utf-8")

    def read(self):
        return self.cuerpo

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False


def _ok(texto, stop_reason="end_turn"):
    return {"id": "msg_1", "type": "message", "role": "assistant", "model": MODELO,
            "content": [{"type": "text", "text": texto}], "stop_reason": stop_reason,
            "usage": {"input_tokens": 500, "output_tokens": 60}}


class _Api:
    """Un urlopen de mentira: anota cada pedido y responde con `redactar(departamento)` o lanza `falla`."""

    def __init__(self, redactar=None, falla=None):
        self.redactar = redactar or (lambda d: f"{d}: SIFEC revisó las fuentes oficiales de hoy.")
        self.falla = falla
        self.pedidos = []

    def __call__(self, pedido, timeout=None):
        cuerpo = json.loads(pedido.data.decode("utf-8"))
        self.pedidos.append((pedido, cuerpo, timeout))
        if self.falla:
            raise self.falla
        depto = re.search(r"Departamento: (.+)", cuerpo["messages"][0]["content"]).group(1)
        return _Respuesta(_ok(self.redactar(depto)))


def _http_error(codigo=429, cuerpo=b'{"type":"error","error":{"type":"rate_limit_error"}}'):
    return urllib.error.HTTPError(tarea.API_URL, codigo, "simulado", {}, io.BytesIO(cuerpo))


# ---------------------------------------------------------------------------------------
# BD simulada
# ---------------------------------------------------------------------------------------
def _columnas(sql: str) -> list[str]:
    """Nombres de columna de un 'select a, b as c, t.d from ...' (para cur.description)."""
    campos = re.search(r"select\s+(.*?)\s+from\s", sql, re.S | re.I).group(1)
    salida = []
    for campo in campos.split(","):
        campo = campo.strip()
        if " as " in campo:
            campo = campo.split(" as ")[-1]
        salida.append(campo.split(".")[-1].strip())
    return salida


class _Cursor:
    def __init__(self, conn):
        self.conn, self.ultima, self.description = conn, None, None

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False

    def execute(self, sql, params=None):
        self.conn.registro.append((sql, params))
        self.ultima = sql
        tabla = self.conn.tablas.get(sql)
        if tabla is not None:
            self.description = [(c,) for c in _columnas(sql)]

    def executemany(self, sql, filas):
        self.conn.registro.append((sql, list(filas)))

    def fetchone(self):
        assert self.ultima == tarea.SQL_HAY_TABLA, self.ultima
        return (self.conn.migrada, self.conn.hay_hidro, AHORA)

    def fetchall(self):
        filas = self.conn.tablas[self.ultima]
        return [tuple(f.get(c) for c in _columnas(self.ultima)) for f in filas]


class _Conexion:
    """Anota cada sentencia; `crudo` son las filas que devuelven las consultas de lectura."""

    def __init__(self, crudo=None, migrada=True):
        self.migrada, self.registro = migrada, []
        crudo = crudo or _crudo()
        self.hay_hidro = crudo.get("hidro") is not None
        self.tablas = {
            tarea.SQL_ALERTAS: crudo["alertas"], tarea.SQL_CAUDAL: crudo["caudales"], tarea.SQL_LLUVIA: crudo["lluvia"],
            tarea.SQL_AVISOS: crudo["avisos"], tarea.SQL_RIOS_VIGILADOS: crudo["rios"],
            tarea.SQL_ENFEN: [crudo["enfen"]] if crudo.get("enfen") else [],
            tarea.SQL_PREVIOS: list(crudo.get("previos", {}).values()),
            tarea.SQL_PROXIMAS: crudo["proximas"], tarea.SQL_LATIDOS: crudo["latidos"] or [],
            tarea.SQL_ANA: crudo["ana"] or [], tarea.SQL_HIDRO: crudo["hidro"] or [],
        }

    def cursor(self):
        return _Cursor(self)

    def params(self, sql):
        return [p for s, p in self.registro if s == sql]


# ---------------------------------------------------------------------------------------
# Insumos
# ---------------------------------------------------------------------------------------
class TestInsumos(unittest.TestCase):
    def test_cajamarca_con_aviso_rio_y_lluvia(self):
        i = tarea.armar_insumos("Cajamarca", _crudo(), AHORA)
        self.assertEqual((i["nivel"], i["etiqueta"]), ("alerta", "Alerta"))
        # un aviso de SENAMHI y un río cuentan; la lluvia medida no es oficial
        self.assertEqual(i["alertas_oficiales"], 2)
        self.assertEqual([(a["referencia"], a["color"]) for a in i["avisos_senamhi"]], [("SENAMHI aviso 377", "naranja")])
        self.assertEqual([r["referencia"] for r in i["rios_crecida"]], ["Chilete (Jequetepeque)"])
        self.assertEqual([e["estacion"] for e in i["lluvia_sobre_referencia"]], ["CHOTA GORE"])
        self.assertEqual(i["rios"], {"estaciones": 2, "con_nivel_de_alerta": 2, "pasan_su_nivel": 1,
                                     "cerca_de_su_nivel": 0, "muy_bajos": 0})
        self.assertEqual(i["lluvia"], {"estaciones": 2, "con_lluvia": 1, "max_mm_hora": 12.4,
                                       "estacion_max": "CHOTA GORE", "sobre_referencia": 1, "pasan_referencia": 1})
        # el río vigilado: aviso naranja sobre su cuenca = atentos (su estación está tranquila)
        rio = i["rio_vigilado"]
        self.assertEqual((rio["nombre"], rio["nivel"], rio["medicion_ana"]), ("Río Mashcón", "atentos", True))
        self.assertIn("aviso naranja de SENAMHI por lluvias sobre su cuenca", rio["senales"][0])
        e = i["enfen"]
        self.assertEqual((e["corto"], e["quien"], e["comunicado"], e["fecha_legible"], e["atrasado"]),
                         ("alerta", "El Niño costero", "CO 17-2026", "9 oct", False))
        # horas en hora de Perú: la última lectura real de caudal, no la mayor por texto
        self.assertEqual(i["horas"]["caudal"], "14 oct 06:00")
        self.assertEqual(i["horas"]["lluvia"], "14 oct 06:30")
        self.assertEqual(i["horas"]["revisado"], "14 oct 07:00")

    def test_piura_sin_alertas_con_cobertura_es_normal(self):
        i = tarea.armar_insumos("Piura", _crudo(), AHORA)
        self.assertEqual((i["nivel"], i["etiqueta"], i["alertas_oficiales"]), ("normal", "Normal", 0))
        self.assertEqual((i["rios"]["con_nivel_de_alerta"], i["lluvia"]["estaciones"]), (1, 1))
        self.assertIsNone(i["rio_vigilado"])

    def test_sin_nada_que_revisar_es_sin_dato(self):
        i = tarea.armar_insumos("Loreto", _crudo(), AHORA)
        self.assertEqual((i["nivel"], i["etiqueta"]), ("sin_dato", "Sin datos"))
        self.assertEqual(i["lluvia"]["estaciones"], 0)

    def test_solo_lluvia_medida_es_aviso_atentos(self):
        i = tarea.armar_insumos("Cajamarca", _crudo(alertas=[LLUVIA]), AHORA)
        self.assertEqual((i["nivel"], i["etiqueta"], i["alertas_oficiales"]), ("aviso", "Atentos a la lluvia", 0))

    def test_solo_aviso_amarillo(self):
        i = tarea.armar_insumos("Cajamarca", _crudo(alertas=[AVISO_AMARILLO]), AHORA)
        self.assertEqual((i["nivel"], i["etiqueta"], i["alertas_oficiales"]), ("aviso", "Aviso amarillo", 1))

    def test_rio_muy_bajo_no_pasa_de_aviso(self):
        # un río en vaciante no es una crecida: aunque ANA lo publique en emergencia, el semáforo dice 'aviso'
        # (la misma regla que nivelDeAlertas en lib/nivel.js) y se sigue contando y diciendo "río muy bajo"
        self.assertEqual(tarea.nivel_de_alertas([NIVEL_BAJO]), "aviso")
        self.assertEqual(tarea.nivel_de_alertas([NIVEL_BAJO, {**NIVEL_BAJO, "nivel": "alerta"}]), "aviso")
        self.assertEqual(tarea.nivel_de_alertas([NIVEL_BAJO, AVISO]), "alerta")          # el aviso naranja sí manda
        i = tarea.armar_insumos("Loreto", _crudo(alertas=[NIVEL_BAJO]), AHORA)
        self.assertEqual((i["nivel"], i["etiqueta"], i["alertas_oficiales"], i["rios"]["muy_bajos"]),
                         ("aviso", "Río muy bajo", 1, 1))
        self.assertEqual(i["rios_bajos"][0]["nivel"], "emergencia")   # el dato de ANA se conserva tal cual
        titular, _ = tarea.titular_reglas({**i, "huella": tarea.huella(i)})
        self.assertTrue(titular.startswith("Loreto: 1 río muy bajo según ANA."), titular)
        # Loreto con aviso amarillo + 5 ríos muy bajos (el caso real del 19-10-2026): aviso, no alerta ni emergencia
        bajos = [{**NIVEL_BAJO, "referencia": f"Estación {k} (Río)", "nivel": "alerta" if k else "emergencia"} for k in range(5)]
        i = tarea.armar_insumos("Loreto", _crudo(alertas=[AVISO_LORETO, *bajos]), AHORA)
        self.assertEqual((i["nivel"], i["etiqueta"], i["alertas_oficiales"]), ("aviso", "Aviso", 6))   # como lib/nivel.js
        self.assertIn("5 ríos muy bajos según ANA", tarea.titular_reglas({**i, "huella": tarea.huella(i)})[0])
        # el modelo no recibe la palabra "emergencia" por un río bajo
        self.assertNotIn("emergencia", tarea.hechos(i).split("Río muy bajo")[1].split("\n")[0])
        self.assertIn("Río muy bajo (vaciante) según ANA (Estación 0 (Río))", tarea.hechos(i))

    def test_rio_vigilado_en_alerta_por_su_estacion(self):
        caudales = [_caudal("Mashcón", "Mashcon", "Cajamarca", 1.7, 1.5, 2.0, unidad="m")]
        i = tarea.armar_insumos("Cajamarca", _crudo(alertas=[], caudales=caudales, rios=RIOS), AHORA)
        rio = i["rio_vigilado"]
        self.assertEqual(rio["nivel"], "alerta")
        self.assertIn("pasó su nivel de alerta según ANA: lleva 1,7 m", rio["senales"][0])

    def test_enfen_atrasado_y_no_activo(self):
        viejo = {**ENFEN_NO_ACTIVO, "fecha": date(2026, 9, 1)}
        e = tarea.armar_insumos("Lima", _crudo(enfen=viejo), AHORA)["enfen"]
        self.assertEqual((e["corto"], e["atrasado"]), ("sin alerta", True))
        self.assertIsNone(tarea.armar_insumos("Lima", _crudo(enfen=None), AHORA)["enfen"])

    def test_huella_ignora_las_horas(self):
        a = tarea.armar_insumos("Cajamarca", _crudo(), AHORA)
        b = tarea.armar_insumos("Cajamarca", _crudo(), datetime(2026, 10, 14, 13, 0, tzinfo=timezone.utc))
        self.assertNotEqual(a["horas"], b["horas"])
        self.assertEqual(tarea.huella(a), tarea.huella(b))
        self.assertEqual(tarea.huella({**a, "huella": "x", "llm_descartado": "y"}), tarea.huella(a))
        self.assertNotEqual(tarea.huella(a), tarea.huella({**a, "nivel": "normal"}))


# ---------------------------------------------------------------------------------------
# Respaldo determinista
# ---------------------------------------------------------------------------------------
class TestReglas(unittest.TestCase):
    def test_cajamarca(self):
        i = _insumos()
        titular, detalle = tarea.titular_reglas(i)
        # sin "vigente o por empezar": alerta_actual ya no muestra los días que todavía no empiezan
        self.assertTrue(titular.startswith("Cajamarca: aviso naranja de SENAMHI por lluvias, 1 río en alerta según ANA y "
                                           "lluvia por encima de la referencia de SENAMHI en 1 estación."), titular)
        self.assertLessEqual(len(titular), tarea.MAX_CARACTERES)
        self.assertIn("Río Mashcón: tiene aviso naranja de SENAMHI por lluvias sobre su cuenca.", detalle)
        self.assertIn("En la última hora llovió en 1 de sus 2 estaciones de SENAMHI (lo más: 12,4 mm en CHOTA GORE).", detalle)
        self.assertIn("El Niño costero: alerta según el ENFEN (comunicado).", detalle)
        self.assertIn("Fuentes (hora de Perú): avisos de SENAMHI leídos el 14 oct 06:30; caudales de ANA del 14 oct 06:00; "
                      "lluvia de SENAMHI hasta las 06:30 del 14 oct; comunicado ENFEN CO 17-2026 del 9 oct.", detalle)

    def test_normal_dice_que_se_reviso(self):
        titular, _ = tarea.titular_reglas(_insumos("Piura"))
        self.assertTrue(titular.startswith("Piura: sin avisos de SENAMHI; su río con nivel de alerta de ANA no lo pasa, "
                                           "y su estación de lluvia con dato reciente no pasa la referencia de SENAMHI."),
                        titular)

    def test_sin_datos_nunca_dice_normal(self):
        titular, detalle = tarea.titular_reglas(_insumos("Loreto", enfen=ENFEN_NO_ACTIVO))
        self.assertIn("SIFEC no tiene aquí ríos con nivel de alerta de ANA ni estaciones de SENAMHI", titular)
        self.assertIn("ENFEN: sin alerta de El Niño ni La Niña", titular)
        for palabra in ("normal", "tranquil", "calma"):
            self.assertNotIn(palabra, titular.lower())
            self.assertNotIn(palabra, detalle.lower())

    def test_todos_los_departamentos_caben_y_pasan_la_validacion(self):
        # el titular de reglas cumple las mismas reglas que se le exigen al modelo
        for depto in tarea.ZONAS:
            i = _insumos(depto)
            titular, _ = tarea.titular_reglas(i)
            self.assertLessEqual(len(titular), tarea.MAX_CARACTERES, depto)
            self.assertEqual(tarea.validar(titular, i), titular, depto)

    def test_titular_corto_cabe_en_la_tarjeta(self):
        # <= 110 caracteres, sin El Niño ni fuentes, y pasa la misma validación que se le exige al modelo
        for depto in tarea.ZONAS:
            i = _insumos(depto)
            corto = tarea.titular_corto(i)
            self.assertLessEqual(len(corto), tarea.MAX_CORTO, (depto, corto))
            self.assertTrue(corto.startswith(depto + ":"), corto)
            self.assertNotIn("ENFEN", corto)
            self.assertNotIn("Niño", corto)
            self.assertNotIn("…", corto)
            self.assertEqual(tarea.validar(corto, i), corto, depto)
        # con las tres partes mide 131: se suelta la de menor nivel (la lluvia medida, que no es aviso oficial)
        self.assertEqual(tarea.titular_corto(_insumos()),
                         "Cajamarca: aviso naranja de SENAMHI por lluvias y 1 río en alerta según ANA.")
        self.assertEqual(tarea.titular_corto(_insumos(alertas=[AVISO, LLUVIA])),
                         "Cajamarca: aviso naranja de SENAMHI por lluvias y lluvia sobre la referencia de SENAMHI en 1 estación.")
        self.assertEqual(tarea.titular_corto(_insumos("Piura")),
                         "Piura: sin avisos de SENAMHI; 1 río de ANA y 1 estación de lluvia sin pasar su nivel.")
        self.assertEqual(tarea.titular_corto(_insumos("Loreto")),
                         "Loreto: sin avisos de SENAMHI; SIFEC no tiene aquí ríos ni estaciones de lluvia que pueda revisar.")
        for palabra in ("normal", "tranquil"):
            self.assertNotIn(palabra, tarea.titular_corto(_insumos("Loreto")).lower())
        # lo más grave primero y, si no cabe, se quitan las partes de menor nivel desde el final
        muchos = [{**AVISO, "referencia": f"SENAMHI aviso {k}"} for k in range(3)]
        rios = [{**CAUDAL_ALERTA, "referencia": f"Río {k}", "nivel": "emergencia"} for k in range(2)]
        bajos = [{**NIVEL_BAJO, "zona": "Cajamarca", "referencia": f"Bajo {k}"} for k in range(4)]
        i = _insumos(alertas=[*muchos, *rios, *bajos, LLUVIA])
        corto = tarea.titular_corto(i)
        self.assertLessEqual(len(corto), tarea.MAX_CORTO)
        self.assertEqual(corto, "Cajamarca: 2 ríos en emergencia según ANA y 3 avisos de SENAMHI por lluvias (el más alto, naranja).")
        # el nombre más largo con los dos conteos sigue cabiendo
        largo = _insumos("Madre de Dios", alertas=[], caudales=[_caudal(f"E{k}", f"R{k}", "MADRE DE DIOS", 1.0, 10.0, 20.0) for k in range(12)],
                         lluvia=[_lluvia(f"L{k}", "MADRE DE DIOS", 0.0) for k in range(25)])
        self.assertEqual(tarea.titular_corto(largo), "Madre de Dios: sin avisos de SENAMHI; 12 ríos de ANA y 25 estaciones "
                                                     "de lluvia sin pasar su nivel.")

    def test_recorta_frases_opcionales_antes_que_la_principal(self):
        i = _insumos()
        with mock.patch.object(tarea, "MAX_CARACTERES", 160):
            titular, _ = tarea.titular_reglas(i)
        self.assertLessEqual(len(titular), 160)
        self.assertTrue(titular.startswith("Cajamarca: aviso naranja"))
        self.assertNotIn("ENFEN", titular)


# ---------------------------------------------------------------------------------------
# Pedido al modelo y validación de su texto
# ---------------------------------------------------------------------------------------
class TestPedido(unittest.TestCase):
    def test_cuerpo_con_las_cifras_fijadas(self):
        i = _insumos()
        cuerpo = tarea.cuerpo_pedido(i, MODELO)
        self.assertEqual((cuerpo["model"], cuerpo["max_tokens"], cuerpo["temperature"]), (MODELO, 200, 0))
        self.assertEqual([m["role"] for m in cuerpo["messages"]], ["user"])
        hechos = cuerpo["messages"][0]["content"]
        for linea in ("Departamento: Cajamarca", "Nivel general calculado por SIFEC: alerta (rótulo: Alerta)",
                      "Alertas y avisos oficiales vigentes: 2", "Aviso de SENAMHI (SENAMHI aviso 377), color naranja",
                      "Río que pasó su nivel de alerta según ANA (Chilete (Jequetepeque))",
                      "máximo 12,4 mm en CHOTA GORE", "Río vigilado Río Mashcón: nivel atentos",
                      "ENFEN: Alerta de El Niño Costero", "Titular de referencia escrito por reglas"):
            self.assertIn(linea, hechos)
        self.assertIn("no calcules", cuerpo["system"])
        self.assertIn("240 caracteres", cuerpo["system"])

    def test_pedido_http(self):
        api = _Api()
        texto = tarea.pedir_llm(_insumos(), "sk-prueba", MODELO, abrir=api)
        self.assertEqual(texto, "Cajamarca: SIFEC revisó las fuentes oficiales de hoy.")
        [(pedido, cuerpo, timeout)] = api.pedidos
        self.assertEqual((pedido.full_url, pedido.get_method(), timeout), (tarea.API_URL, "POST", tarea.TIMEOUT_S))
        cabeceras = {k.lower(): v for k, v in pedido.header_items()}
        self.assertEqual(cabeceras["x-api-key"], "sk-prueba")
        self.assertEqual(cabeceras["anthropic-version"], "2023-06-01")
        self.assertEqual(cabeceras["content-type"], "application/json")
        self.assertEqual(cuerpo["model"], MODELO)

    def test_error_http_sale_como_runtimeerror(self):
        with self.assertRaises(RuntimeError) as ctx:
            tarea.pedir_llm(_insumos(), "sk", MODELO, abrir=_Api(falla=_http_error(429)))
        self.assertIn("HTTP 429", str(ctx.exception))
        self.assertIn("rate_limit_error", str(ctx.exception))

    def test_respuesta_cortada_o_vacia(self):
        with self.assertRaises(tarea.RespuestaInvalida):
            tarea.texto_de_respuesta(_ok("Cajamarca: ...", stop_reason="max_tokens"))
        with self.assertRaises(tarea.RespuestaInvalida):
            tarea.texto_de_respuesta({**_ok(""), "content": []})
        self.assertEqual(tarea.texto_de_respuesta(_ok(" Cajamarca: x ")), " Cajamarca: x ")


class TestValidar(unittest.TestCase):
    BUENO = ("Cajamarca: aviso naranja de SENAMHI por lluvias y el río Jequetepeque pasó su nivel de alerta según ANA "
             "(80 m³/s). El Niño costero: alerta según el ENFEN.")

    def rechaza(self, texto, i=None, motivo=""):
        with self.assertRaises(tarea.RespuestaInvalida) as ctx:
            tarea.validar(texto, i or _insumos())
        self.assertIn(motivo, str(ctx.exception))

    def test_acepta_y_limpia(self):
        self.assertEqual(tarea.validar(f"  “{self.BUENO}”\n", _insumos()), self.BUENO)

    def test_largo_url_emoji_y_formato(self):
        self.rechaza(self.BUENO + " x" * 100, motivo="caracteres")
        self.rechaza("Cajamarca: aviso naranja. Más en https://senamhi.gob.pe", motivo="URL")
        self.rechaza("Cajamarca: aviso naranja. Más en senamhi.gob.pe", motivo="URL")
        self.rechaza("Cajamarca: aviso naranja de SENAMHI \U0001F327", motivo="emojis")
        self.rechaza("**Cajamarca**: aviso naranja", motivo="emojis")
        self.rechaza("", motivo="vacío")

    def test_empieza_con_el_departamento(self):
        self.rechaza("Hoy en Cajamarca hay aviso naranja de SENAMHI.", motivo="departamento")
        # con o sin tilde, da igual
        tarea.validar("Ancash: aviso naranja de SENAMHI.", _insumos("Áncash", alertas=[{**AVISO, "zona": "Áncash"}]))

    def test_cifras_solo_de_los_insumos(self):
        self.rechaza("Cajamarca: aviso naranja de SENAMHI; cayeron 95 mm en Chota.", motivo="95")
        self.rechaza("Cajamarca: el río Jequetepeque lleva 80,5 m³/s según ANA.", motivo="80.5")
        # las que sí están: 80, 70, 12,4 (del detalle y los valores), 377, el año del comunicado
        tarea.validar("Cajamarca: aviso naranja 377 de SENAMHI; el Jequetepeque lleva 80 m³/s (alerta: 70). "
                      "En Chota GORE llovió 12,4 mm.", _insumos())
        # la huella (hexadecimal) no cuenta como cifra permitida
        i = _insumos()
        i["huella"] = "99887766aabbccdd"
        self.rechaza("Cajamarca: aviso naranja de SENAMHI; 99 avisos.", i, motivo="99")

    def test_no_afirma_mas_peligro_que_las_fuentes(self):
        self.rechaza("Cajamarca: emergencia por lluvias de SENAMHI.", motivo="grave")
        self.rechaza("Cajamarca: el río Jequetepeque se desbordó según ANA.", motivo="grave")
        self.rechaza("Cajamarca: inundaciones en Chota.", motivo="grave")
        # con un río en emergencia, sí puede decirlo
        em = _insumos(alertas=[{**CAUDAL_ALERTA, "nivel": "emergencia"}])
        tarea.validar("Cajamarca: el río Jequetepeque pasó su nivel de emergencia según ANA (80 m³/s).", em)
        # sin ninguna alerta no habla de peligro ni riesgo
        self.rechaza("Piura: riesgo de lluvias.", _insumos("Piura"), motivo="peligro")

    def test_sin_datos_no_dice_normal(self):
        i = _insumos("Loreto", enfen=ENFEN_NO_ACTIVO)
        self.rechaza("Loreto: todo normal.", i, motivo="normal")
        self.rechaza("Loreto: sin alertas.", i, motivo="sin alertas")
        self.rechaza("Loreto: tranquilo según SENAMHI.", i, motivo="tranquil")
        # el estado del ENFEN no es una afirmación sobre la zona
        tarea.validar("Loreto: SIFEC no tiene aquí ríos ni estaciones que revisar. ENFEN: sin alerta de El Niño ni La Niña.", i)

    def test_con_alertas_no_dice_que_no_hay(self):
        self.rechaza("Cajamarca: sin alertas de ANA; aviso naranja de SENAMHI.", motivo="sí los hay")
        self.rechaza("Cajamarca: sin avisos de SENAMHI.", motivo="sí los hay")
        tarea.validar("Cajamarca: aviso naranja de SENAMHI por lluvias. ENFEN: sin alerta de El Niño ni La Niña.",
                      _insumos(enfen=ENFEN_NO_ACTIVO))

    def test_rio_vigilado_sin_senales(self):
        # sin ningún aviso suyo puede decirse; con su aviso hidrológico arriba, entre los del departamento, no
        # (test_indeterminado_amarillo_como_el_naranja_y_una_sola_vez)
        i = _insumos(rios=[{**RIOS[0], "avisos_lluvia": []}])
        self.assertEqual(i["rio_vigilado"], {"nombre": "Río Mashcón", "nivel": "sin_senales", "senales": [],
                                             "medicion_ana": True})
        texto = "Cajamarca: aviso naranja de SENAMHI por lluvias; el río Mashcón, sin señales de crecida."
        self.assertEqual(tarea.validar(texto, i), texto)


# ---------------------------------------------------------------------------------------
# Qué se escribe para un departamento
# ---------------------------------------------------------------------------------------
class TestRedactar(unittest.TestCase):
    def setUp(self):
        logging.disable(logging.ERROR)
        self.addCleanup(logging.disable, logging.NOTSET)
        self.i = tarea.armar_insumos("Cajamarca", _crudo(), AHORA)
        self.h = tarea.huella(self.i)

    def redactar(self, previo=None, clave="sk", api=None, estado=None):
        self.api = api or _Api()
        self.estado = estado or _estado()
        return tarea.redactar(self.i, previo, clave, MODELO, self.estado, abrir=self.api)

    def test_sin_clave_sale_por_reglas(self):
        r = self.redactar(clave="")
        self.assertEqual((r["origen"], r["modelo"], r["nivel"]), ("reglas", None, "alerta"))
        self.assertTrue(r["titular"].startswith("Cajamarca: aviso naranja"))
        self.assertEqual(r["titular_corto"], tarea.titular_corto(self.i))
        self.assertEqual(json.loads(r["insumos"])["huella"], self.h)
        self.assertEqual(self.api.pedidos, [])

    def test_con_clave_y_cambio_redacta_el_modelo(self):
        r = self.redactar()
        self.assertEqual((r["origen"], r["modelo"], r["titular"]),
                         ("llm", MODELO, "Cajamarca: SIFEC revisó las fuentes oficiales de hoy."))
        self.assertTrue(r["titular_corto"].startswith("Cajamarca: aviso naranja"))   # el corto siempre es por reglas
        self.assertEqual(len(self.api.pedidos), 1)
        self.assertEqual(self.estado["fallas_seguidas"], 0)

    def test_texto_invalido_se_descarta_y_no_se_repite(self):
        api = _Api(redactar=lambda d: f"{d}: cayeron 95 mm; más en https://x.pe")
        r = self.redactar(api=api)
        self.assertEqual((r["origen"], r["modelo"]), ("reglas", None))
        self.assertEqual([d["departamento"] for d in self.estado["descartados"]], ["Cajamarca"])
        insumos = json.loads(r["insumos"])
        self.assertIn("URL", insumos["llm_descartado"])
        self.assertEqual(insumos["huella"], self.h)
        # la corrida siguiente, con los mismos insumos, no vuelve a pedir (temperature 0: saldría igual)
        previo = {"departamento": "Cajamarca", "origen": "reglas", "huella": self.h, "llm_descartado": insumos["llm_descartado"]}
        r2 = self.redactar(previo=previo)
        self.assertTrue(r2.get("sin_cambio"))
        self.assertEqual(self.api.pedidos, [])

    def test_api_caida_con_cambio_escribe_reglas(self):
        r = self.redactar(api=_Api(falla=_http_error(500)))
        self.assertEqual(r["origen"], "reglas")
        self.assertNotIn("llm_descartado", json.loads(r["insumos"]))
        self.assertEqual(self.estado["fallas_seguidas"], 1)
        self.assertIn("HTTP 500", self.estado["avisos"][0])

    def test_api_caida_sin_cambio_conserva_el_anterior_y_refresca_la_fila(self):
        # el titular guardado se queda (SQL_SIN_CAMBIO no toca titular ni origen), pero revisado_en, detalle e
        # insumos se refrescan: si no, con la API caída la fila envejece y el avisador deja de leerla
        previo = {"departamento": "Cajamarca", "origen": "reglas", "huella": self.h, "llm_descartado": None}
        r = self.redactar(previo=previo, api=_Api(falla=OSError("sin red")))
        self.assertEqual(set(r), {"departamento", "titular_corto", "detalle", "insumos", "huella", "sin_cambio", "conservado"})
        self.assertEqual((r["huella"], r["sin_cambio"], r["conservado"]), (self.h, True, True))
        self.assertEqual(len(self.api.pedidos), 1)
        self.assertEqual(self.estado["fallas_seguidas"], 1)

    def test_el_descarte_se_conserva_con_los_mismos_insumos(self):
        # sin esto, SQL_SIN_CAMBIO borraba llm_descartado y la corrida siguiente volvía a pedir el mismo texto
        previo = {"departamento": "Cajamarca", "origen": "reglas", "huella": self.h, "llm_descartado": "trae una URL"}
        r = self.redactar(previo=previo)
        self.assertEqual(self.api.pedidos, [])
        self.assertTrue(r["sin_cambio"])
        self.assertNotIn("conservado", r)
        insumos = json.loads(r["insumos"])
        self.assertEqual((insumos["llm_descartado"], insumos["huella"]), ("trae una URL", self.h))

    def test_sin_cambio_con_titular_del_modelo_no_llama(self):
        previo = {"departamento": "Cajamarca", "origen": "llm", "huella": self.h, "llm_descartado": None}
        r = self.redactar(previo=previo)
        # la huella va para SQL_SIN_CAMBIO: solo refresca la fila si sigue siendo la de esos insumos
        self.assertEqual(set(r), {"departamento", "titular_corto", "detalle", "insumos", "huella", "sin_cambio"})
        self.assertEqual(r["huella"], self.h)
        self.assertLessEqual(len(r["titular_corto"]), tarea.MAX_CORTO)
        self.assertEqual(self.api.pedidos, [])

    def test_sin_cambio_pero_por_reglas_reintenta_al_tener_clave(self):
        # el titular guardado salió por reglas (no había clave o la API falló) y nada cambió: se intenta
        previo = {"departamento": "Cajamarca", "origen": "reglas", "huella": self.h, "llm_descartado": None}
        r = self.redactar(previo=previo)
        self.assertEqual(r["origen"], "llm")
        self.assertEqual(len(self.api.pedidos), 1)

    def test_tras_tres_fallas_seguidas_o_pasado_el_plazo_no_insiste(self):
        estado = {**_estado(), "fallas_seguidas": tarea.MAX_FALLAS_SEGUIDAS}
        r = self.redactar(estado=estado)
        self.assertEqual(r["origen"], "reglas")
        self.assertEqual(self.api.pedidos, [])
        with mock.patch.object(tarea, "PLAZO_S", -1):
            r = self.redactar()
        self.assertEqual(r["origen"], "reglas")
        self.assertEqual(self.api.pedidos, [])


# ---------------------------------------------------------------------------------------
# La tarea completa con la BD simulada
# ---------------------------------------------------------------------------------------
class TestTarea(unittest.TestCase):
    def setUp(self):
        logging.disable(logging.ERROR)
        self.addCleanup(logging.disable, logging.NOTSET)

    def correr(self, conn=None, clave="", api=None):
        conn = conn or _Conexion()
        conn.registro.clear()
        self.api = api or _Api()

        @contextmanager
        def falso_conectar():
            yield conn

        ajustes = types.SimpleNamespace(llm_key=clave, llm_modelo=MODELO)
        with mock.patch.object(tarea, "conectar", falso_conectar), mock.patch.object(tarea, "ajustes", lambda: ajustes):
            devuelto = tarea.actualizar(AHORA, abrir=self.api)
        [(servicio, datos)] = conn.params(SQL_LATIDO)      # el latido se escribe siempre
        self.assertEqual(servicio, "titular")
        resumen = json.loads(datos)
        self.assertEqual(resumen, devuelto)
        return conn, resumen

    def test_sin_migracion_solo_latido(self):
        conn, resumen = self.correr(_Conexion(migrada=False))
        self.assertEqual(resumen["fallas"], ["migracion"])
        self.assertEqual(conn.params(tarea.SQL_TITULAR), [])

    def test_primera_corrida_por_reglas(self):
        conn, resumen = self.correr()
        [filas] = conn.params(tarea.SQL_TITULAR)
        self.assertEqual(len(filas), 25)
        self.assertEqual({f["departamento"] for f in filas}, set(tarea.ZONAS))
        for f in filas:
            self.assertEqual((f["origen"], f["modelo"]), ("reglas", None))
            self.assertLessEqual(len(f["titular"]), tarea.MAX_CARACTERES)
            self.assertLessEqual(len(f["titular_corto"]), tarea.MAX_CORTO)
            self.assertIn(f["nivel"], ("normal", "aviso", "alerta", "emergencia", "sin_dato"))
            self.assertTrue(f["titular"].startswith(f["departamento"] + ":"), f["titular"])
            self.assertIn("huella", json.loads(f["insumos"]))
        por = {f["departamento"]: f for f in filas}
        self.assertEqual((por["Cajamarca"]["nivel"], por["Piura"]["nivel"], por["Loreto"]["nivel"], por["Callao"]["nivel"]),
                         ("alerta", "normal", "sin_dato", "sin_dato"))
        self.assertEqual({k: resumen[k] for k in ("departamentos", "llm", "reglas", "sin_cambio", "conservados", "modelo", "fallas")},
                         {"departamentos": 25, "llm": 0, "reglas": 25, "sin_cambio": 0, "conservados": 0, "modelo": None,
                          "fallas": []})
        self.assertIn("sin clave de API (SIMPAC_LLM_KEY): titulares por reglas", resumen["avisos"])
        # las escrituras van después del candado y en la misma conexión que el latido
        sentencias = [s for s, _ in conn.registro]
        self.assertLess(sentencias.index(tarea.SQL_CANDADO), sentencias.index(tarea.SQL_TITULAR))
        self.assertEqual(sentencias[-1], SQL_LATIDO)

    def test_segunda_corrida_sin_cambios_conserva_los_titulares(self):
        conn, _ = self.correr()
        [filas] = conn.params(tarea.SQL_TITULAR)
        previos = {f["departamento"]: {"departamento": f["departamento"], "titular": f["titular"], "origen": f["origen"],
                                       "huella": json.loads(f["insumos"])["huella"], "llm_descartado": None} for f in filas}
        conn2 = _Conexion(_crudo(previos=previos))
        _, resumen = self.correr(conn2)
        self.assertEqual(conn2.params(tarea.SQL_TITULAR), [])
        [filas2] = conn2.params(tarea.SQL_SIN_CAMBIO)
        self.assertEqual(len(filas2), 25)
        self.assertTrue(all(len(f["titular_corto"]) <= tarea.MAX_CORTO for f in filas2))   # también sin cambios
        self.assertEqual((resumen["reglas"], resumen["sin_cambio"]), (0, 25))

    def test_sql_escribe_el_corto(self):
        self.assertIn("titular_corto = excluded.titular_corto", tarea.SQL_TITULAR)
        self.assertIn("titular_corto = %(titular_corto)s", tarea.SQL_SIN_CAMBIO)

    def test_con_clave_redacta_el_modelo_una_vez_por_departamento(self):
        conn, resumen = self.correr(clave="sk")
        self.assertEqual(len(self.api.pedidos), 25)
        [filas] = conn.params(tarea.SQL_TITULAR)
        self.assertTrue(all(f["origen"] == "llm" and f["modelo"] == MODELO for f in filas))
        self.assertEqual((resumen["llm"], resumen["reglas"], resumen["modelo"], resumen["fallas"]), (25, 0, MODELO, []))
        # cada pedido lleva las cifras del departamento y temperature 0
        for _, cuerpo, _ in self.api.pedidos:
            self.assertEqual((cuerpo["temperature"], cuerpo["max_tokens"]), (0, 200))

    def test_api_caida_no_borra_nada(self):
        conn, _ = self.correr()
        [filas] = conn.params(tarea.SQL_TITULAR)
        previos = {f["departamento"]: {"departamento": f["departamento"], "titular": f["titular"], "origen": "llm",
                                       "huella": json.loads(f["insumos"])["huella"], "llm_descartado": None} for f in filas}
        # Cajamarca cambió (se fue el aviso); el resto sigue igual y con titular del modelo
        conn2 = _Conexion(_crudo(alertas=[CAUDAL_ALERTA, LLUVIA], previos=previos))
        _, resumen = self.correr(conn2, clave="sk", api=_Api(falla=_http_error(529)))
        [nuevos] = conn2.params(tarea.SQL_TITULAR)
        self.assertEqual([(f["departamento"], f["origen"]) for f in nuevos], [("Cajamarca", "reglas")])
        [iguales] = conn2.params(tarea.SQL_SIN_CAMBIO)
        self.assertEqual(len(iguales), 24)
        self.assertEqual((resumen["reglas"], resumen["sin_cambio"], resumen["conservados"], resumen["fallas"]),
                         (1, 24, 0, ["llm"]))
        self.assertTrue(any("HTTP 529" in a for a in resumen["avisos"]))

    def test_descartados_en_el_latido(self):
        api = _Api(redactar=lambda d: f"{d}: emergencia total, cayeron 999 mm.")
        conn, resumen = self.correr(clave="sk", api=api)
        [filas] = conn.params(tarea.SQL_TITULAR)
        self.assertTrue(all(f["origen"] == "reglas" for f in filas))
        self.assertEqual(len(resumen["descartados"]), 25)
        self.assertEqual(resumen["descartados"][0]["departamento"], "Amazonas")
        self.assertEqual(resumen["fallas"], [])   # descartar no es una falla de la API

    def test_con_la_api_caida_todas_las_filas_se_refrescan(self):
        # corrida 1 con la API caída: los 25 por reglas. Corrida 2, misma lectura y API caída: los 3 primeros de ZONAS
        # reintentan (origen 'reglas') y fallan, el resto ya no insiste; los 25 refrescan revisado_en
        caida = urllib.error.URLError("sin red")
        conn, r1 = self.correr(clave="sk", api=_Api(falla=caida))
        [filas] = conn.params(tarea.SQL_TITULAR)
        self.assertEqual((len(filas), r1["reglas"], r1["fallas"]), (25, 25, ["llm"]))
        previos = {f["departamento"]: {"departamento": f["departamento"], "titular": f["titular"], "origen": f["origen"],
                                       "huella": json.loads(f["insumos"])["huella"], "llm_descartado": None} for f in filas}
        conn2 = _Conexion(_crudo(previos=previos))
        _, r2 = self.correr(conn2, clave="sk", api=_Api(falla=caida))
        self.assertEqual(conn2.params(tarea.SQL_TITULAR), [])
        [refrescadas] = conn2.params(tarea.SQL_SIN_CAMBIO)
        self.assertEqual(sorted(f["departamento"] for f in refrescadas), sorted(tarea.ZONAS))
        self.assertTrue(all(f["leido_en"] == AHORA for f in refrescadas))
        self.assertEqual((r2["sin_cambio"], r2["conservados"], r2["fallas"]), (22, 3, ["llm"]))
        self.assertEqual([f["departamento"] for f in refrescadas if f.get("conservado")], list(tarea.ZONAS[:3]))



# ---------------------------------------------------------------------------------------
# Contrato de niveles por departamento: llega o no a la ciudad de referencia
# ---------------------------------------------------------------------------------------
def _area(nivel, cobertura=None, en_capital=None, zona="Arequipa", referencia="SENAMHI aviso 528"):
    return {"tipo": "aviso", "referencia": referencia, "zona": zona, "nivel": nivel,
            "detalle": "Lluvias de fuerte intensidad en la sierra sur, del 14 al 15 oct", "valor": None, "umbral": None,
            "ventana_h": None, "ts": TS, "lat": None, "lon": None, "hasta": None, "cobertura": cobertura,
            "en_capital": en_capital}


# Atalaya (Ucayali): a unos 275 km de Pucallpa, la ciudad de referencia
ATALAYA = {"tipo": "caudal", "referencia": "Atalaya (Ucayali)", "zona": "Ucayali", "nivel": "alerta",
           "detalle": "Nivel 8.2 m, subiendo (nivel de alerta de ANA: 8 m)", "valor": 8.2, "umbral": 8.0, "ventana_h": None,
           "ts": TS, "lat": -10.7300, "lon": -73.7550, "hasta": None, "cobertura": None, "en_capital": False}


class TestContratoNiveles(unittest.TestCase):
    def assertValida(self, i):
        titular, _ = tarea.titular_reglas(i)
        corto = tarea.titular_corto(i)
        self.assertEqual(tarea.validar(titular, i), titular)
        self.assertEqual(tarea.validar(corto, i), corto)
        self.assertLessEqual(len(corto), tarea.MAX_CORTO, corto)
        return titular, corto

    def test_aviso_rojo_que_no_llega_a_la_ciudad_cuenta_como_aviso(self):
        i = _insumos("Arequipa", alertas=[_area("emergencia", cobertura=0.1, en_capital=False)])
        self.assertEqual((i["nivel"], i["etiqueta"]), ("aviso", "Aviso rojo en parte"))
        [a] = i["avisos_senamhi"]
        self.assertEqual((a["nivel"], a["nivel_efectivo"], a["color"], a["parcial"]), ("emergencia", "aviso", "rojo", True))
        titular, corto = self.assertValida(i)
        self.assertTrue(titular.startswith("Arequipa: aviso rojo de SENAMHI por lluvias en parte de Arequipa."), titular)
        self.assertEqual(corto, "Arequipa: aviso rojo de SENAMHI por lluvias en parte de Arequipa.")
        self.assertIn("llega solo a una parte de Arequipa (en el departamento cuenta como aviso)", tarea.hechos(i))

    def test_aviso_que_cubre_un_cuarto_o_llega_a_la_ciudad_cuenta_entero(self):
        for kw in ({"cobertura": 0.25, "en_capital": False}, {"cobertura": 0.05, "en_capital": True},
                   {"cobertura": None, "en_capital": True}):
            i = _insumos("Arequipa", alertas=[_area("emergencia", **kw)])
            self.assertEqual((i["nivel"], i["etiqueta"]), ("emergencia", "Aviso rojo"), kw)
            self.assertTrue(tarea.titular_reglas(i)[0].startswith("Arequipa: aviso rojo de SENAMHI por lluvias."), kw)

    def test_sin_en_capital_ni_cobertura_es_como_antes(self):
        i = _insumos("Arequipa", alertas=[_area("emergencia")])
        self.assertEqual((i["nivel"], i["avisos_senamhi"][0]["parcial"]), ("emergencia", False))

    def test_filas_por_nivel_del_mismo_aviso(self):
        # el mapa del día: amarillo en todo el departamento, rojo solo en una provincia lejos de la ciudad
        alertas = [_area("aviso", cobertura=0.9, en_capital=True), _area("emergencia", cobertura=0.08, en_capital=False)]
        i = _insumos("Arequipa", alertas=alertas)
        self.assertEqual(i["nivel"], "aviso")
        self.assertEqual((len(i["avisos_senamhi"]), i["alertas_oficiales"]), (1, 1))
        self.assertTrue(tarea.titular_reglas(i)[0].startswith("Arequipa: aviso rojo de SENAMHI por lluvias en parte de Arequipa."))
        # naranja en todo el departamento y rojo solo en una parte: cuenta naranja y se dice el rojo
        alertas = [_area("alerta", cobertura=0.6, en_capital=True), _area("emergencia", cobertura=0.08, en_capital=False)]
        i = _insumos("Arequipa", alertas=alertas)
        self.assertEqual((i["nivel"], i["etiqueta"]), ("alerta", "Aviso naranja"))
        titular, corto = self.assertValida(i)
        self.assertTrue(titular.startswith("Arequipa: aviso naranja de SENAMHI por lluvias (rojo en parte de Arequipa)."), titular)

    def test_varios_avisos_con_el_mas_alto_en_parte(self):
        alertas = [_area("aviso", cobertura=0.9, en_capital=True, referencia="SENAMHI aviso 527"),
                   _area("emergencia", cobertura=0.1, en_capital=False)]
        i = _insumos("Arequipa", alertas=alertas)
        self.assertEqual(i["nivel"], "aviso")
        self.assertTrue(tarea.titular_reglas(i)[0].startswith(
            "Arequipa: 2 avisos de SENAMHI por lluvias (el más alto, rojo, en parte de Arequipa)."))

    def test_rio_en_alerta_lejos_de_la_ciudad(self):
        i = _insumos("Ucayali", alertas=[ATALAYA])
        km = round(tarea._km_a_la_ciudad("Ucayali", ATALAYA["lat"], ATALAYA["lon"]))
        self.assertGreater(km, 100)
        self.assertEqual((i["nivel"], i["alertas_oficiales"]), ("aviso", 1))
        [r] = i["rios_crecida"]
        self.assertEqual((r["parcial"], r["estacion"], r["rio"], r["km"], r["ciudad"]), (True, "Atalaya", "Ucayali", km, "Pucallpa"))
        titular, corto = self.assertValida(i)
        self.assertTrue(titular.startswith(f"Ucayali: río Ucayali en alerta según ANA en Atalaya, a {km} km de Pucallpa."), titular)
        self.assertEqual(corto, f"Ucayali: río Ucayali en alerta según ANA, a {km} km de Pucallpa.")
        # ANA lo publica en emergencia: se puede decir (es el dato de la fuente) aunque el semáforo diga aviso
        i = _insumos("Ucayali", alertas=[{**ATALAYA, "nivel": "emergencia"}])
        self.assertEqual(i["nivel"], "aviso")
        self.assertValida(i)
        # dos lejos: se cuentan sin nombrarlos
        i = _insumos("Ucayali", alertas=[ATALAYA, {**ATALAYA, "referencia": "Puerto Breu (Yurúa)"}])
        self.assertIn("2 ríos en alerta según ANA en otras partes de Ucayali", tarea.titular_reglas(i)[0])

    def test_rio_que_llega_a_la_ciudad_cuenta_entero(self):
        i = _insumos("Ucayali", alertas=[{**ATALAYA, "en_capital": True}])
        self.assertEqual(i["nivel"], "alerta")
        self.assertTrue(tarea.titular_reglas(i)[0].startswith("Ucayali: 1 río en alerta según ANA."))

    def test_rio_muy_bajo_sigue_en_aviso(self):
        self.assertEqual(_insumos("Loreto", alertas=[{**NIVEL_BAJO, "en_capital": True}])["nivel"], "aviso")


# ---------------------------------------------------------------------------------------
# Avisos hidrológicos de SENAMHI (alerta tipo 'aviso_hidro')
# ---------------------------------------------------------------------------------------
HIDRO = {"tipo": "aviso_hidro", "referencia": "SENAMHI hidro N.º 1935", "zona": "Huánuco", "nivel": "alerta",
         "detalle": "INCREMENTO DEL NIVEL DEL RÍO PACHITEA - ESTACIÓN PUERTO INCA, hasta el 16 oct", "valor": None,
         "umbral": None, "ventana_h": None, "ts": TS, "lat": -9.3790, "lon": -74.9670,
         "hasta": datetime(2026, 10, 16, 5, 0, tzinfo=timezone.utc), "cobertura": None, "en_capital": True}


class TestAvisoHidrologico(unittest.TestCase):
    def test_es_un_aviso_oficial_de_senamhi_sobre_un_rio(self):
        i = _insumos("Huánuco", alertas=[HIDRO])
        self.assertEqual((i["nivel"], i["etiqueta"], i["alertas_oficiales"]), ("alerta", "Alerta", 1))
        [h] = i["avisos_hidro"]
        self.assertEqual((h["rio"], h["color"], h["parcial"]), ("Pachitea", "naranja", False))
        titular, _ = tarea.titular_reglas(i)
        self.assertTrue(titular.startswith("Huánuco: aviso hidrológico naranja de SENAMHI por el río Pachitea."), titular)
        self.assertNotIn("ANA", titular.split(".")[0])          # no es un caudal de ANA
        self.assertEqual(tarea.titular_corto(i), "Huánuco: aviso hidrológico naranja de SENAMHI por el río Pachitea.")
        self.assertIn("Aviso hidrológico de SENAMHI (SENAMHI hidro N.º 1935), color naranja por el río Pachitea",
                      tarea.hechos(i))
        self.assertEqual(tarea.validar(titular, i), titular)

    def test_lejos_de_la_ciudad_cuenta_como_aviso(self):
        i = _insumos("Huánuco", alertas=[{**HIDRO, "en_capital": False}])
        km = round(tarea._km_a_la_ciudad("Huánuco", HIDRO["lat"], HIDRO["lon"]))
        self.assertEqual((i["nivel"], i["etiqueta"]), ("aviso", "Aviso"))
        titular, _ = tarea.titular_reglas(i)
        self.assertTrue(titular.startswith(f"Huánuco: aviso hidrológico naranja de SENAMHI por el río Pachitea, a {km} km "
                                           "de Huánuco."), titular)
        self.assertEqual(tarea.validar(titular, i), titular)

    def test_sin_rio_reconocible(self):
        i = _insumos("Huánuco", alertas=[{**HIDRO, "detalle": "Aviso hidrológico vigente"}])
        self.assertTrue(tarea.titular_reglas(i)[0].startswith("Huánuco: aviso hidrológico naranja de SENAMHI."))
        self.assertEqual(tarea._nombre_rio({"detalle": "Crecida del río Marañón en la estación Borja"}), "Marañón")
        self.assertEqual(tarea._nombre_rio({"detalle": "INCREMENTO DEL NIVEL DEL RIO MADRE DE DIOS - ESTACIÓN X"}),
                         "Madre de Dios")

    def test_el_mismo_aviso_no_se_cuenta_dos_veces_con_el_rio_vigilado(self):
        # el aviso 1935 sobre el Mashcón ya es una alerta (lejos de la ciudad: cuenta como aviso); el río vigilado
        # lo trae también en rio_senal: no vuelve a subir el nivel a emergencia ni se repite en el texto
        mashcon = {**HIDRO, "zona": "Cajamarca", "nivel": "emergencia", "en_capital": False,
                   "detalle": "Incremento del nivel del río Mashcón - estación Mashcón", "lat": -7.10, "lon": -78.40}
        rios = [{**RIOS[0], "avisos_lluvia": [], "avisos_hidro": [{"numero": 1935, "nivel": 4, "sentido": "crecida", "fin": None}]}]
        i = _insumos(alertas=[mashcon], rios=rios)
        self.assertEqual(i["nivel"], "aviso")
        self.assertEqual(i["rio_vigilado"]["nivel"], "sin_senales")
        self.assertNotIn("N.º 1935", tarea.titular_reglas(i)[1])
        # pero los hechos del modelo no dejan al río sin señales al lado de su propio aviso rojo: dicen que va arriba
        self.assertEqual(i["rio_vigilado"]["hidro_arriba"], [1935])
        hechos = tarea.hechos(i)
        self.assertIn("- Río vigilado Río Mashcón: su aviso hidrológico de SENAMHI N.º 1935 ya va arriba, con los del "
                      "departamento (no se cuenta dos veces); fuera de él, sin otras señales\n", hechos)
        self.assertNotIn("sin señales", hechos)
        # con otras señales, el nivel del río es el de ellas (sin contar el aviso de arriba) y se dice igual
        con_lluvia = _insumos(alertas=[mashcon], rios=[{**rios[0], "avisos_lluvia": RIOS[0]["avisos_lluvia"]}])
        self.assertEqual((con_lluvia["nivel"], con_lluvia["rio_vigilado"]["nivel"], con_lluvia["rio_vigilado"]["hidro_arriba"]),
                         ("aviso", "atentos", [1935]))
        self.assertIn("- Río vigilado Río Mashcón: su aviso hidrológico de SENAMHI N.º 1935 ya va arriba, con los del "
                      "departamento (no se cuenta dos veces); fuera de él, nivel atentos: tiene aviso naranja de SENAMHI "
                      "por lluvias sobre su cuenca\n", tarea.hechos(con_lluvia))
        # por número aunque el río no se reconozca en el texto del aviso
        sin_rio = {**mashcon, "detalle": "Aviso hidrológico vigente"}
        rio = _insumos(alertas=[sin_rio], rios=rios)["rio_vigilado"]
        self.assertEqual((rio["nivel"], rio["hidro_arriba"]), ("sin_senales", [1935]))
        # dos avisos del río ya contados
        dos = [{"numero": n, "nivel": 4, "sentido": "crecida", "fin": None} for n in (1936, 1935)]
        otro = {**mashcon, "referencia": "SENAMHI hidro N.º 1936"}
        i = _insumos(alertas=[mashcon, otro], rios=[{**rios[0], "avisos_hidro": dos}])
        self.assertEqual(i["rio_vigilado"]["hidro_arriba"], [1935, 1936])
        self.assertIn("- Río vigilado Río Mashcón: sus avisos hidrológicos de SENAMHI N.º 1935 y 1936 ya van arriba, con "
                      "los del departamento (no se cuentan dos veces); fuera de ellos, sin otras señales\n", tarea.hechos(i))

    def test_el_rio_vigilado_sube_el_nivel_del_departamento(self):
        rios = [{**RIOS[0], "avisos_lluvia": [], "avisos_hidro": [{"numero": 1940, "nivel": 3, "sentido": "crecida", "fin": None}]}]
        i = _insumos(alertas=[], rios=rios)
        self.assertEqual((i["nivel"], i["rio_vigilado"]["nivel"]), ("alerta", "alerta"))
        # nada suyo va arriba: los insumos no cambian de forma (ni la huella) y los hechos lo dicen como siempre
        self.assertNotIn("hidro_arriba", i["rio_vigilado"])
        self.assertIn("- Río vigilado Río Mashcón: nivel alerta: tiene aviso hidrológico naranja de SENAMHI (N.º 1940)\n",
                      tarea.hechos(i))
        titular, detalle = tarea.titular_reglas(i)
        self.assertTrue(titular.startswith("Cajamarca: Río Mashcón tiene aviso hidrológico naranja de SENAMHI (N.º 1940)."),
                        titular)
        self.assertEqual(detalle.count("N.º 1940"), 1)
        corto = tarea.titular_corto(i)
        self.assertEqual(corto, "Cajamarca: Río Mashcón tiene aviso hidrológico naranja de SENAMHI.")
        self.assertEqual(tarea.validar(titular, i), titular)
        self.assertEqual(tarea.validar(corto, i), corto)

    def test_sin_sentido_conocido_es_atentos_y_el_descenso_no_cuenta(self):
        rios = [{**RIOS[0], "avisos_lluvia": [], "avisos_hidro": [{"numero": 70615, "nivel": 3, "sentido": "indeterminado"}]}]
        i = _insumos(alertas=[], rios=rios)
        self.assertEqual((i["rio_vigilado"]["nivel"], i["nivel"]), ("atentos", "aviso"))
        self.assertIn("que no dice si el río crece o baja", i["rio_vigilado"]["senales"][0])
        rios = [{**RIOS[0], "avisos_lluvia": [], "avisos_hidro": [{"numero": 70483, "nivel": 4, "sentido": "descenso"}]}]
        self.assertEqual(_insumos(alertas=[], rios=rios)["rio_vigilado"]["nivel"], "sin_senales")

    def test_indeterminado_solo_por_el_rio_vigilado_el_corto_lo_aclara(self):
        # sin su fila en alerta (p. ej. un aviso sin departamento) el aviso que no dice si el río crece o baja cuenta
        # solo por el río vigilado: el corto, que es el cuerpo del push, no lo deja como si fuera de crecida
        for nivel, color in ((2, "amarillo"), (3, "naranja"), (4, "rojo")):
            with self.subTest(color=color):
                rios = [{**RIOS[0], "avisos_lluvia": [],
                         "avisos_hidro": [{"numero": 1700, "nivel": nivel, "sentido": "indeterminado", "fin": None}]}]
                i = _insumos(alertas=[], rios=rios)
                self.assertEqual((i["nivel"], i["rio_vigilado"]["nivel"]), ("aviso", "atentos"))
                titular, _ = tarea.titular_reglas(i)
                self.assertTrue(titular.startswith(f"Cajamarca: Río Mashcón tiene aviso hidrológico {color} de SENAMHI "
                                                   "(N.º 1700), que no dice si el río crece o baja."), titular)
                corto = tarea.titular_corto(i)
                self.assertEqual(corto, f"Cajamarca: Río Mashcón tiene aviso hidrológico {color} de SENAMHI (no dice si "
                                        "crece o baja).")
                for texto in (titular, corto):
                    self.assertEqual(tarea.validar(texto, i), texto)
        # el de crecida sigue sin la aclaración (test_el_rio_vigilado_sube_el_nivel_del_departamento)
        rios = [{**RIOS[0], "avisos_lluvia": [], "avisos_hidro": [{"numero": 1700, "nivel": 2, "sentido": "crecida"}]}]
        self.assertEqual(tarea.titular_corto(_insumos(alertas=[], rios=rios)),
                         "Cajamarca: Río Mashcón tiene aviso hidrológico amarillo de SENAMHI.")

    def test_un_aviso_que_todavia_no_empieza_no_cuenta_en_el_rio_vigilado(self):
        # rio_senal trae el aviso desde que se emite; su alerta (desde = inicio) no se ve en alerta_actual hasta
        # que empieza, y el nivel es el de ahora: no sube a emergencia por un aviso de mañana
        futuro = {"numero": 1990, "nivel": 4, "sentido": "crecida", "inicio": (AHORA + timedelta(days=1)).isoformat(),
                  "fin": None}
        rios = [{**RIOS[0], "avisos_lluvia": [], "avisos_hidro": [futuro]}]
        i = _insumos(alertas=[], rios=rios, caudales=CAUDALES_BAJOS, lluvia=LLUVIA_SECA)
        self.assertEqual((i["rio_vigilado"]["nivel"], i["nivel"]), ("sin_senales", "normal"))
        self.assertNotIn("N.º 1990", tarea.titular_reglas(i)[1])
        # ya empezado, sí
        empezado = {**futuro, "inicio": (AHORA - timedelta(hours=1)).isoformat()}
        rios = [{**RIOS[0], "avisos_lluvia": [], "avisos_hidro": [empezado]}]
        self.assertEqual(_insumos(alertas=[], rios=rios)["nivel"], "emergencia")

    def test_indeterminado_con_su_color_oficial(self):
        # rios.py escribe con nivel 'aviso' un aviso rojo que no dice si el río crece o baja: el color es el oficial
        f = FilaAviso(ca=70615, ce="230715", ce_api="230715", numero=1935, titulo="AVISO HIDROLÓGICO", vigente=True,
                      inicio_dia=HOY, fin_dia=HOY + timedelta(days=2), duracion_h=None, nivel=4, sentido="indeterminado",
                      rio="UCAYALI", estacion="REQUENA")
        alerta = {**HIDRO, "zona": "Loreto", "nivel": "aviso", "detalle": tarea_rios.detalle_alerta(f, {}, 4, "indeterminado"),
                  "en_capital": False, "lat": -5.06, "lon": -73.85}
        i = _insumos("Loreto", alertas=[alerta], rios=[])
        self.assertEqual((i["nivel"], i["etiqueta"]), ("aviso", "Aviso"))
        [h] = i["avisos_hidro"]
        self.assertEqual((h["color"], h["rio"], h.get("sin_sentido"), h["parcial"]), ("rojo", "Ucayali", True, False))
        titular, _ = tarea.titular_reglas(i)
        self.assertTrue(titular.startswith("Loreto: aviso hidrológico rojo de SENAMHI por el río Ucayali, que no dice si el "
                                           "río crece o baja."), titular)
        corto = tarea.titular_corto(i)
        self.assertEqual(corto, "Loreto: aviso hidrológico rojo de SENAMHI por el río Ucayali (no dice si crece o baja).")
        self.assertIn("color rojo por el río Ucayali, no dice si el río crece o baja: en el departamento cuenta como aviso",
                      tarea.hechos(i))
        for texto in (titular, corto):
            self.assertEqual(tarea.validar(texto, i), texto)
        # el de crecida, con el detalle de rios.py: su color y su río
        crecida = {**alerta, "nivel": "alerta", "en_capital": True, "detalle": tarea_rios.detalle_alerta(f, {}, 3, "crecida")}
        [h] = _insumos("Loreto", alertas=[crecida], rios=[])["avisos_hidro"]
        self.assertEqual((h["color"], h["rio"], h.get("sin_sentido")), ("naranja", "Ucayali", None))
        # dos avisos y el más alto sin sentido conocido
        otro = {**crecida, "referencia": "SENAMHI hidro N.º 1936", "nivel": "aviso", "en_capital": True,
                "detalle": tarea_rios.detalle_alerta(f, {}, 2, "crecida")}
        i = _insumos("Loreto", alertas=[alerta, otro], rios=[])
        self.assertTrue(tarea.titular_reglas(i)[0].startswith(
            "Loreto: 2 avisos hidrológicos de SENAMHI (el más alto, rojo, sin decir si el río crece o baja)."))

    def test_indeterminado_amarillo_como_el_naranja_y_una_sola_vez(self):
        # rios.py escribe la fila 'aviso' de un aviso indeterminado de cualquier color, también la del amarillo: el
        # titular lo dice una sola vez (por el departamento) aunque el río vigilado lo traiga en rio_senal, como un naranja
        for nivel, color in ((2, "amarillo"), (3, "naranja")):
            with self.subTest(color=color):
                f = FilaAviso(ca=70700, ce="220213", ce_api="220213", numero=1700, vigente=True, inicio_dia=HOY,
                              titulo="SITUACIÓN ACTUAL DEL NIVEL DEL RÍO MASHCÓN - ESTACIÓN MASHCÓN",
                              fin_dia=HOY + timedelta(days=1), duracion_h=None, nivel=nivel, sentido="indeterminado",
                              rio="MASHCÓN", estacion="MASHCÓN")
                alerta = {**HIDRO, "zona": "Cajamarca", "referencia": "SENAMHI hidro N.º 1700", "nivel": "aviso",
                          "detalle": tarea_rios.detalle_alerta(f, {}, nivel, "indeterminado"), "lat": -7.10, "lon": -78.40}
                rios = [{**RIOS[0], "avisos_lluvia": [],
                         "avisos_hidro": [{"numero": 1700, "nivel": nivel, "sentido": "indeterminado", "fin": None}]}]
                i = _insumos(alertas=[alerta], rios=rios)
                self.assertEqual((i["nivel"], i["etiqueta"], i["alertas_oficiales"]), ("aviso", "Aviso", 1))
                self.assertEqual(i["rio_vigilado"]["nivel"], "sin_senales")
                [h] = i["avisos_hidro"]
                self.assertEqual((h["color"], h["rio"], h.get("sin_sentido"), h["parcial"]), (color, "Mashcón", True, False))
                titular, detalle = tarea.titular_reglas(i)
                self.assertTrue(titular.startswith(f"Cajamarca: aviso hidrológico {color} de SENAMHI por el río Mashcón, "
                                                   "que no dice si el río crece o baja."), titular)
                for texto in (titular, detalle):
                    self.assertEqual(texto.count("aviso hidrológico"), 1, texto)
                self.assertNotIn("N.º 1700", detalle)
                corto = tarea.titular_corto(i)
                self.assertEqual(corto, f"Cajamarca: aviso hidrológico {color} de SENAMHI por el río Mashcón (no dice si "
                                        "crece o baja).")
                for texto in (titular, corto):
                    self.assertEqual(tarea.validar(texto, i), texto)
                # el río vigilado no lo vuelve a contar, pero los hechos del modelo no lo dejan sin señales al lado de la
                # línea de su aviso, y un texto del modelo que lo diga se descarta (nunca falsa calma)
                self.assertEqual(i["rio_vigilado"]["hidro_arriba"], [1700])
                hechos = tarea.hechos(i)
                self.assertIn("- Río vigilado Río Mashcón: su aviso hidrológico de SENAMHI N.º 1700 ya va arriba, con los "
                              "del departamento (no se cuenta dos veces); fuera de él, sin otras señales\n", hechos)
                self.assertNotIn("sin señales", hechos)
                with self.assertRaises(tarea.RespuestaInvalida) as ctx:
                    tarea.validar(f"Cajamarca: aviso hidrológico {color} de SENAMHI por el río Mashcón; el río sigue sin "
                                  "señales de crecida.", i)
                self.assertIn("sin señales", str(ctx.exception))

    def test_sin_rio_en_el_detalle_de_rios_py(self):
        f = FilaAviso(ca=67552, ce="220213", ce_api="220213", numero=12, titulo="AVISO", vigente=True, inicio_dia=HOY,
                      fin_dia=HOY, duracion_h=None, nivel=3, sentido="crecida", estacion="MASHCON")
        self.assertIsNone(tarea._nombre_rio({"detalle": tarea_rios.detalle_alerta(f, {}, 3, "crecida"),
                                             "referencia": "SENAMHI hidro N.º 12"}))
        self.assertIsNone(tarea._nombre_rio({"detalle": tarea_rios.detalle_alerta(f, {}, 3, "indeterminado")}))

    def test_numero_con_el_anio(self):
        # rios.py agrega el año cuando dos avisos en curso comparten número
        self.assertEqual(tarea._numero("SENAMHI hidro N.º 12 de 2026"), 12)
        self.assertEqual(tarea._numero("SENAMHI hidro N° 7"), 7)
        self.assertEqual((tarea._numero(1935), tarea._numero("1935"), tarea._numero(None)), (1935, 1935, None))
        # el mismo aviso no se cuenta dos veces: como alerta (lejos de la ciudad: aviso) y por el río vigilado
        sin_rio = {**HIDRO, "zona": "Cajamarca", "referencia": "SENAMHI hidro N.º 12 de 2026", "nivel": "emergencia",
                   "en_capital": False, "detalle": "SENAMHI emitió un aviso hidrológico rojo por crecida de un río.",
                   "lat": -7.10, "lon": -78.40}
        rios_ = [{**RIOS[0], "avisos_lluvia": [], "avisos_hidro": [{"numero": 12, "nivel": 4, "sentido": "crecida", "fin": None}]}]
        i = _insumos(alertas=[sin_rio], rios=rios_)
        self.assertEqual((i["nivel"], i["rio_vigilado"]["nivel"]), ("aviso", "sin_senales"))

    def test_si_el_nivel_sale_del_rio_vigilado_el_corto_lo_dice(self):
        # el push manda el corto de cuerpo: "EMERGENCIA en Cajamarca" tiene que decir de dónde sale
        rios_ = [{**RIOS[0], "avisos_lluvia": [], "avisos_hidro": [{"numero": 1990, "nivel": 4, "sentido": "crecida", "fin": None}]}]
        i = _insumos(alertas=[AVISO_AMARILLO], rios=rios_)
        self.assertEqual((i["nivel"], i["etiqueta"]), ("emergencia", "Emergencia"))
        corto = tarea.titular_corto(i)
        self.assertEqual(corto, "Cajamarca: Río Mashcón tiene aviso hidrológico rojo de SENAMHI y aviso amarillo de SENAMHI "
                                "por lluvias.")
        titular, detalle = tarea.titular_reglas(i)
        self.assertTrue(titular.startswith("Cajamarca: aviso amarillo de SENAMHI por lluvias. Río Mashcón: tiene aviso "
                                           "hidrológico rojo de SENAMHI (N.º 1990)."), titular)
        self.assertEqual(detalle.count("N.º 1990"), 1)
        for texto in (titular, corto):
            self.assertEqual(tarea.validar(texto, i), texto)
        mensaje = push.armar_mensaje("Cajamarca", i["nivel"], corto, AHORA, "alerta")
        self.assertEqual(mensaje["notification"]["title"], "SIFEC: EMERGENCIA en Cajamarca")
        self.assertIn("Río Mashcón", mensaje["notification"]["body"])
        # con una fuente caída la frase del río se queda en el titular (no es de las que se quitan)
        con_falta = _insumos(alertas=[AVISO_AMARILLO], rios=rios_, caudales=CAUDALES_VIEJOS, ana=ANA_CAIDA,
                             latidos=_latidos(ingesta=LATIDO_ANA_CAIDA))
        self.assertIn("Río Mashcón: tiene aviso hidrológico rojo de SENAMHI (N.º 1990).", tarea.titular_reglas(con_falta)[0])
        self.assertTrue(tarea.titular_corto(con_falta).startswith("Cajamarca: Río Mashcón tiene aviso hidrológico rojo"))
        # si el río no cuenta más que las alertas, el corto no lo nombra (como antes)
        self.assertNotIn("Mashcón", tarea.titular_corto(_insumos()))


# ---------------------------------------------------------------------------------------
# Fuentes que no respondieron: nunca son calma
# ---------------------------------------------------------------------------------------
def _latidos(**cambios):
    """LATIDOS con los cambios por servicio: _latidos(avisos={'ts': ..., 'resumen': {...}})."""
    return [{**l, **cambios.get(l["servicio"], {})} for l in LATIDOS]


def _hidro(estacion, rio, depto, nivel, hace_min=60):
    """Una fila de hidro_senamhi_actual (SQL_HIDRO): la estación de SENAMHI con su lectura de hace `hace_min`."""
    return {"estacion": estacion, "rio": rio, "departamento": depto, "fecha_hora": AHORA - timedelta(minutes=hace_min),
            "nivel_alerta": nivel}


CAPTURA_VIEJA = datetime(2026, 10, 14, 8, 40, tzinfo=timezone.utc)          # 03:40 en Lima
ANA_CAIDA = [{"departamento": "CAJAMARCA", "ultima": "2026-10-14 03:00", "captura": CAPTURA_VIEJA},
             {"departamento": "PIURA", "ultima": "2026-10-14 03:00", "captura": CAPTURA_VIEJA}]
CAUDALES_VIEJOS = [{**c, "hora": "03:00"} for c in CAUDALES]
LATIDO_ANA_CAIDA = {"resumen": {"fallas": ["ana:2026-10-14"], "caudal": None}}
# la ingesta que no consultó a ANA porque el relevo de ANA estaba fresco (guardar.guardar con Pasada.ana_relevo)
LATIDO_INGESTA_SIN_ANA = {"fallas": [], "caudal": None, "alertas": None,
                          "ana": {"relevo": "sifec-worker@pc-lima", "ts": "2026-10-14T11:00:00+00:00"}}


def _latido_relevo(hace_min=30, **cambios):
    """Fila del latido 'ana' (relevo_ana.actualizar) escrita hace `hace_min` minutos."""
    resumen = {"caudal": 140, "alertas": 1, "fechas": {"2026-10-13": "completo", "2026-10-14": "completo"},
               "fallas": [], "avisos": [], **cambios}
    return {"servicio": "ana", "ts": AHORA - timedelta(minutes=hace_min), "resumen": resumen}


class TestFuentes(unittest.TestCase):
    def test_ana_caida_no_es_normal(self):
        i = _insumos("Piura", caudales=CAUDALES_VIEJOS, ana=ANA_CAIDA, latidos=_latidos(ingesta=LATIDO_ANA_CAIDA))
        self.assertEqual(i["nivel"], "sin_dato")
        self.assertEqual([(f["fuente"], f["afecta_nivel"]) for f in i["faltan"]], [("ana", True)])
        self.assertEqual(i["rios"]["con_nivel_de_alerta"], 0)       # la lectura de las 03:00 ya no vale
        titular, _ = tarea.titular_reglas(i)
        self.assertTrue(titular.startswith("Piura: sin avisos de SENAMHI; su estación de lluvia con dato reciente no pasa la "
                                           "referencia de SENAMHI. No sabemos cómo están los ríos: ANA no envía mediciones de "
                                           "sus ríos desde las 03:00."), titular)
        corto = tarea.titular_corto(i)
        self.assertEqual(corto, "Piura: ríos sin datos de ANA desde las 03:00; sin avisos de SENAMHI vigentes.")
        for texto in (titular, corto):
            self.assertEqual(tarea.validar(texto, i), texto)
            self.assertNotIn("normal", texto.lower())

    def test_sin_falla_en_el_latido_dice_que_no_llegan_datos(self):
        i = _insumos("Piura", caudales=CAUDALES_VIEJOS, ana=ANA_CAIDA)
        self.assertIn("No sabemos cómo están los ríos: no llegan mediciones de ANA de sus ríos desde las 03:00.", tarea.titular_reglas(i)[0])

    def test_con_alertas_el_nivel_se_queda_y_se_agrega_la_nota(self):
        i = _insumos(caudales=CAUDALES_VIEJOS, ana=ANA_CAIDA, latidos=_latidos(ingesta=LATIDO_ANA_CAIDA))
        self.assertEqual(i["nivel"], "alerta")
        titular, _ = tarea.titular_reglas(i)
        self.assertTrue(titular.startswith("Cajamarca: aviso naranja de SENAMHI por lluvias, 1 río en alerta según ANA y lluvia "
                                           "por encima de la referencia de SENAMHI en 1 estación. No sabemos cómo están los "
                                           "ríos: ANA no envía mediciones de sus ríos desde las 03:00."), titular)
        self.assertIn("ríos sin datos de ANA desde las 03:00", tarea.titular_corto(i))
        # con una fuente caída el modelo tampoco puede decir que algo está normal
        with self.assertRaises(tarea.RespuestaInvalida):
            tarea.validar("Cajamarca: aviso naranja de SENAMHI; los ríos están normales según ANA.", i)

    def test_la_cobertura_sale_de_las_lecturas_guardadas_no_de_caudal_actual(self):
        # ANA dejó de responder hace horas: caudal_actual ya no trae nada de Cajamarca, pero sus ríos siguen ahí
        i = _insumos(alertas=[], caudales=[], lluvia=[], rios=[], ana=ANA_CAIDA)
        self.assertEqual((i["nivel"], i["sin_cobertura"]), ("sin_dato", False))
        titular, _ = tarea.titular_reglas(i)
        self.assertNotIn("SIFEC no tiene aquí ríos", titular)
        self.assertTrue(titular.startswith("Cajamarca: sin avisos de SENAMHI vigentes. No sabemos cómo están los ríos"), titular)

    def test_solo_estaciones_de_rio_bajo_no_dan_calma(self):
        # Loreto: ANA solo midió Enapu, de vaciante (umbral_emergencia < umbral_alerta). Un río bajo no dice nada de
        # una crecida: sin_dato como en la web (riosZona "solo_bajas") y la app (SOLO_BAJAS), aunque haya lluvia
        enapu = _caudal("Enapu", "Amazonas", "LORETO", 92.1, 90.0, 87.0, unidad="m.s.n.m")
        ana = [*ANA, {"departamento": "LORETO", "ultima": "2026-10-14 06:00", "captura": TS}]
        lluvia = [*LLUVIA_ESTACIONES, _lluvia("SAN ROQUE", "LORETO", 0.0)]
        i = _insumos("Loreto", alertas=[], caudales=[enapu], ana=ana, lluvia=lluvia, rios=[])
        self.assertEqual((i["nivel"], [f["fuente"] for f in i["faltan"]]), ("sin_dato", ["ana"]))
        self.assertEqual(i["rios"]["con_nivel_de_alerta"], 0)
        self.assertEqual(i["faltan"][0]["texto"], "No sabemos cómo están los ríos: las estaciones de ANA medidas en "
                                                  "Loreto solo tienen nivel de alerta por río bajo.")
        titular, _ = tarea.titular_reglas(i)
        self.assertIn("solo tienen nivel de alerta por río bajo", titular)
        self.assertNotIn("no lo pasa", titular)
        # con una estación de crecida medida, el río sí está cubierto
        tamshiyacu = _caudal("Tamshiyacu", "Amazonas", "LORETO", 110.0, 117.0, 118.0, unidad="m.s.n.m")
        i = _insumos("Loreto", alertas=[], caudales=[enapu, tamshiyacu], ana=ana, lluvia=lluvia, rios=[])
        self.assertEqual((i["nivel"], i["faltan"], i["rios"]["con_nivel_de_alerta"]), ("normal", [], 1))
        # la hidrometría de SENAMHI toda en normal hace las veces de ANA, como con ANA sin datos
        hidro = [_hidro("REQUENA", "Ucayali", "Loreto", "normal")]
        i = _insumos("Loreto", alertas=[], caudales=[enapu], ana=ana, lluvia=lluvia, rios=[], hidro=hidro)
        self.assertEqual((i["nivel"], i["faltan"]), ("normal", []))
        # y si marca algo, se dice con la falta
        hidro = [_hidro("REQUENA", "Ucayali", "Loreto", "naranja")]
        i = _insumos("Loreto", alertas=[], caudales=[enapu], ana=ana, lluvia=lluvia, rios=[], hidro=hidro)
        self.assertEqual(i["nivel"], "sin_dato")
        self.assertIn("SENAMHI marca en naranja su estación Requena, del río Ucayali.", i["faltan"][0]["texto"])

    def test_estacion_que_reporta_una_vez_al_dia_sigue_valiendo(self):
        # Pucallpa reporta a las 07:00: con ANA respondiendo, la lectura de ayer todavía es la del río
        pucallpa = {**_caudal("Pucallpa", "Ucayali", "UCAYALI", 140.5, 143.0, 145.0, unidad="m.s.n.m", hora="07:00"),
                    "fecha": date(2026, 10, 13)}
        ana = [*ANA, {"departamento": "UCAYALI", "ultima": "2026-10-13 07:00", "captura": TS}]
        i = _insumos("Ucayali", alertas=[], caudales=[pucallpa], ana=ana)
        self.assertEqual((i["nivel"], i["faltan"], i["rios"]["con_nivel_de_alerta"]), ("normal", [], 1))

    def test_departamento_sin_lecturas_de_ana_desde_hace_dias(self):
        # ANA llega al resto del país, pero no de Ucayali desde hace más de DIARIA_H horas: como un corte largo,
        # con la fecha de su última lectura
        ana = [*ANA, {"departamento": "UCAYALI", "ultima": "2026-10-12 07:00", "captura": TS}]
        i = _insumos("Ucayali", alertas=[], caudales=[], ana=ana)
        self.assertEqual(i["nivel"], "sin_dato")
        self.assertIn("No sabemos cómo están los ríos de Ucayali: los caudales de ANA no llegan a SIFEC desde el 12 oct.",
                      tarea.titular_reglas(i)[0])
        self.assertEqual(tarea.titular_corto(i), "Ucayali: ríos sin datos de ANA desde el 12 oct; sin avisos de SENAMHI "
                                                 "vigentes.")

    def test_una_lectura_reciente_de_senamhi_en_normal_basta(self):
        i = _insumos("Piura", caudales=CAUDALES_VIEJOS, ana=ANA_CAIDA, hidro=[_hidro("SAUZAL", "Piura", "Piura", "normal")])
        self.assertEqual((i["nivel"], i["faltan"]), ("normal", []))
        self.assertIn("nivel_alerta", tarea.SQL_HIDRO)

    def test_senamhi_en_rojo_no_reemplaza_a_ana(self):
        # ANA no responde y la única estación de SENAMHI con lectura reciente marca rojo: eso no es una alerta en
        # ningún lado (hidrometria.py no las crea), así que tampoco se puede decir que los ríos están bien
        hidro = [_hidro("PTE. SANCHEZ CERRO", "Piura", "Piura", "rojo"), _hidro("SAUZAL", "Piura", "PIURA", "normal")]
        i = _insumos("Piura", caudales=CAUDALES_VIEJOS, ana=ANA_CAIDA, hidro=hidro,
                     latidos=_latidos(ingesta=LATIDO_ANA_CAIDA))
        self.assertEqual(i["nivel"], "sin_dato")
        [falta] = i["faltan"]
        self.assertEqual((falta["fuente"], falta["afecta_nivel"]), ("ana", True))
        self.assertEqual(falta["texto"], "No sabemos cómo están los ríos: ANA no envía mediciones de sus ríos desde las 03:00. "
                                         "SENAMHI marca en rojo su estación Pte. Sanchez Cerro, del río Piura.")
        self.assertEqual(falta["senamhi"], [{"estacion": "PTE. SANCHEZ CERRO", "rio": "Piura", "nivel": "rojo"}])
        titular, _ = tarea.titular_reglas(i)
        self.assertIn("SENAMHI marca en rojo su estación Pte. Sanchez Cerro, del río Piura.", titular)
        corto = tarea.titular_corto(i)
        self.assertEqual(corto, "Piura: ríos sin datos de ANA desde las 03:00; SENAMHI marca en rojo el río Piura.")
        for texto in (titular, corto):
            self.assertEqual(tarea.validar(texto, i), texto)
            self.assertNotIn("normal", texto.lower())
        # una alerta que caducó en push_estado no vuelve a la calma por esto
        fila = {"nivel": i["nivel"], "faltan": i["faltan"]}
        self.assertIsNone(push.decidir("alerta", fila["nivel"], push.confiable(fila)))

    def test_senamhi_en_amarillo_tampoco_y_se_cuentan_las_demas(self):
        hidro = [_hidro("SAUZAL", "Piura", "Piura", "amarillo"), _hidro("ARDILLA", None, "Piura", "naranja"),
                 _hidro("MONTERRICO", "Chira", "Piura", "amarillo"), _hidro("PARAJE GRANDE", "Chira", "Piura", "normal")]
        i = _insumos("Piura", caudales=CAUDALES_VIEJOS, ana=ANA_CAIDA, hidro=hidro)
        self.assertEqual(i["nivel"], "sin_dato")
        self.assertTrue(i["faltan"][0]["texto"].endswith(
            "SENAMHI marca en naranja su estación Ardilla (y 2 estaciones más en amarillo)."), i["faltan"][0]["texto"])
        self.assertIn("SENAMHI marca en naranja su estación Ardilla", tarea.titular_corto(i))
        self.assertEqual([e["estacion"] for e in i["faltan"][0]["senamhi"]], ["ARDILLA", "MONTERRICO", "SAUZAL"])
        # la BD no ordena las filas: otro orden da los mismos insumos (y la misma huella)
        self.assertEqual(_insumos("Piura", caudales=CAUDALES_VIEJOS, ana=ANA_CAIDA, hidro=hidro[::-1])["huella"], i["huella"])

    def test_senamhi_viejo_o_sin_nivel_no_cuenta(self):
        vieja = [_hidro("SAUZAL", "Piura", "Piura", "normal", hace_min=4 * 60)]       # más de FRESCO_H
        sin_nivel = [_hidro("SAUZAL", "Piura", "Piura", None)]                       # nivel que el conector no conoce
        for hidro in (vieja, sin_nivel):
            i = _insumos("Piura", caudales=CAUDALES_VIEJOS, ana=ANA_CAIDA, hidro=hidro)
            self.assertEqual((i["nivel"], [f["fuente"] for f in i["faltan"]]), ("sin_dato", ["ana"]))
            self.assertNotIn("SENAMHI marca", i["faltan"][0]["texto"])
        # con ANA al día la hidrometría no se mira: el río de ANA manda
        self.assertEqual(_insumos("Piura", hidro=[_hidro("SAUZAL", "Piura", "Piura", "rojo")])["faltan"], [])

    def test_un_corte_largo_de_ana_no_vacia_la_cobertura(self):
        # del 2 al 16 dic de 2026 no llegó ninguna lectura de ANA y el 17 solo de 4 departamentos: Piura tiene su
        # última lectura de hace 17 días y sigue siendo un departamento con ríos de ANA (sin_dato, nunca normal)
        self.assertNotIn("fecha >=", tarea.SQL_ANA)
        self.assertNotIn("interval", tarea.SQL_ANA)
        ana = [{"departamento": "CAJAMARCA", "ultima": "2026-10-14 06:00", "captura": TS},
               {"departamento": "PIURA", "ultima": "2026-09-27 07:00", "captura": datetime(2026, 9, 27, 13, 0, tzinfo=timezone.utc)}]
        caudales = [c for c in CAUDALES if c["departamento"] != "PIURA"]       # caudal_actual ya no trae a Piura
        i = _insumos("Piura", alertas=[], caudales=caudales, ana=ana)
        self.assertEqual((i["nivel"], [f["fuente"] for f in i["faltan"]]), ("sin_dato", ["ana"]))
        self.assertIn("No sabemos cómo están los ríos de Piura: los caudales de ANA no llegan a SIFEC desde el 27 set.",
                      tarea.titular_reglas(i)[0])
        # todo el país sin lecturas nuevas desde hace 16 días: ANA no llega a ninguno de sus departamentos
        viejas = [{**f, "ultima": "2026-09-28 06:00", "captura": datetime(2026, 9, 28, 12, 0, tzinfo=timezone.utc)} for f in ana]
        for depto in ("Piura", "Cajamarca"):
            i = _insumos(depto, alertas=[], caudales=[], ana=viejas, rios=[])
            self.assertEqual((i["nivel"], [f["fuente"] for f in i["faltan"]]), ("sin_dato", ["ana"]), depto)
            self.assertEqual(i["faltan"][0]["texto"], f"No sabemos cómo están los ríos de {depto}: los caudales de ANA no "
                                                      "llegan a SIFEC desde el 28 set.")

    def test_desde_cuando_con_otra_falla_en_la_misma_corrida(self):
        # fallando_desde cuenta la racha de cualquier falla: 'aviso 377' falla hace 3 días y 'tabla' desde esta corrida
        hace_dias = (AHORA - timedelta(days=3)).isoformat()
        mezcla = {"resumen": {"fallas": ["aviso 377", "tabla"], "fallando_desde": hace_dias, "ok_en": hace_dias}}
        i = _insumos("Piura", latidos=_latidos(avisos=mezcla))
        self.assertEqual(i["nivel"], "sin_dato")
        self.assertIn("No pudimos leer los avisos de SENAMHI en la última consulta (las 06:30).", tarea.titular_reglas(i)[0])
        self.assertEqual(tarea.titular_corto(i), "Piura: avisos de SENAMHI sin leer en la última consulta (las 06:30).")
        # solo la falla que tumba la lista: su racha es la de la lista
        sola = {"resumen": {"fallas": ["tabla"], "fallando_desde": hace_dias, "ok_en": hace_dias}}
        self.assertIn("No pudimos leer los avisos de SENAMHI desde las 07:00 del 11 oct.",
                      tarea.titular_reglas(_insumos("Piura", latidos=_latidos(avisos=sola)))[0])
        # el aviso de 24 h con otra falla al lado tampoco dice desde cuándo
        con_24h = {"resumen": {"fallas": ["lluvia24h", "aviso 377"], "fallando_desde": hace_dias}}
        detalle = tarea.titular_reglas(_insumos("Piura", latidos=_latidos(avisos=con_24h)))[1]
        self.assertIn("No pudimos leer el aviso de lluvia de 24 horas de SENAMHI en la última consulta (las 06:30).", detalle)

    def test_avisos_sin_leer(self):
        # el latido de avisos tiene 3 h (la tarea corre cada hora): la lista no se está leyendo
        viejo = {"ts": datetime(2026, 10, 14, 9, 0, tzinfo=timezone.utc), "resumen": {"fallas": []}}
        i = _insumos("Piura", latidos=_latidos(avisos=viejo))
        self.assertEqual((i["nivel"], [f["fuente"] for f in i["faltan"]]), ("sin_dato", ["avisos"]))
        titular, _ = tarea.titular_reglas(i)
        self.assertTrue(titular.startswith("Piura: su río con nivel de alerta de ANA no lo pasa, y su estación de lluvia con "
                                           "dato reciente no pasa la referencia de SENAMHI. No pudimos leer los avisos de "
                                           "SENAMHI desde las 04:00."), titular)
        self.assertNotIn("sin avisos", titular)        # no se sabe si hay avisos
        self.assertEqual(tarea.titular_corto(i), "Piura: avisos de SENAMHI sin leer desde las 04:00.")
        # vale para todos los departamentos, también para los que no tienen nada más que revisar
        loreto = _insumos("Loreto", latidos=_latidos(avisos=viejo))
        self.assertTrue(tarea.titular_reglas(loreto)[0].startswith("Loreto: no pudimos leer los avisos de SENAMHI desde las "
                                                                   "04:00. SIFEC no tiene aquí ríos"))
        # con avisos vigentes leídos antes, el nivel se queda (alerta_actual sigue mostrándolos) y se agrega la nota
        self.assertEqual(_insumos(latidos=_latidos(avisos=viejo))["nivel"], "alerta")

    def test_desde_cuando_no_se_leen_los_avisos(self):
        con_desde = {"resumen": {"fallas": ["tabla"], "fallando_desde": "2026-10-14T09:10:00.123456+00:00",
                                 "ok_en": "2026-10-14T08:00:00+00:00"}}
        self.assertIn("No pudimos leer los avisos de SENAMHI desde las 04:10.",
                      tarea.titular_reglas(_insumos("Piura", latidos=_latidos(avisos=con_desde)))[0])
        solo_ok = {"resumen": {"fallas": ["tabla incompleta"], "ok_en": "2026-10-13T20:00:00+00:00"}}
        self.assertIn("No pudimos leer los avisos de SENAMHI desde las 15:00 del 13 oct.",
                      tarea.titular_reglas(_insumos("Piura", latidos=_latidos(avisos=solo_ok)))[0])
        nada = {"resumen": {"fallas": ["tabla"]}}
        self.assertIn("No pudimos leer los avisos de SENAMHI en la última consulta (las 06:30).",
                      tarea.titular_reglas(_insumos("Piura", latidos=_latidos(avisos=nada)))[0])
        nunca = [l for l in LATIDOS if l["servicio"] != "avisos"]
        self.assertIn("No pudimos leer los avisos de SENAMHI.", tarea.titular_reglas(_insumos("Piura", latidos=nunca))[0])

    def test_fallas_que_no_tumban_la_lista(self):
        un_aviso = {"resumen": {"fallas": ["aviso 377"]}}
        self.assertEqual(_insumos("Piura", latidos=_latidos(avisos=un_aviso))["nivel"], "normal")

    def test_aviso_de_24_horas_sin_leer_solo_se_anota(self):
        i = _insumos("Piura", latidos=_latidos(avisos={"resumen": {"fallas": ["lluvia24h"]}}))
        self.assertEqual(i["nivel"], "normal")
        titular, detalle = tarea.titular_reglas(i)
        self.assertNotIn("24 horas", titular)
        self.assertIn("No pudimos leer el aviso de lluvia de 24 horas de SENAMHI en la última consulta (las 06:30).", detalle)
        self.assertEqual(tarea.validar(titular, i), titular)

    def test_avisos_hidrologicos_sin_leer_donde_hay_rios(self):
        lista = {"resumen": {"fallas": ["lista"], "fallando_desde": "2026-10-14T10:00:00+00:00"}}
        i = _insumos("Piura", latidos=_latidos(rios=lista))
        self.assertEqual(i["nivel"], "sin_dato")
        self.assertIn("No pudimos leer los avisos hidrológicos de SENAMHI desde las 05:00.", tarea.titular_reglas(i)[0])
        # donde no hay ríos que mirar no cambia nada
        self.assertEqual(_insumos("Loreto", latidos=_latidos(rios=lista))["faltan"], [])

    def test_sin_latidos_leidos_no_se_inventa_una_falla(self):
        self.assertEqual(_insumos("Piura", latidos=None)["faltan"], [])

    def test_la_lluvia_sin_leer_va_en_el_detalle(self):
        umbrales = {"resumen": {"fallas": ["umbrales"], "fallando_desde": "2026-10-14T10:00:00+00:00"}}
        i = _insumos("Piura", latidos=_latidos(lluvia_nacional=umbrales))
        self.assertEqual(i["nivel"], "normal")
        self.assertIn("No pudimos leer la lluvia de las estaciones de SENAMHI desde las 05:00.", tarea.titular_reglas(i)[1])


class TestAnaRespondio(unittest.TestCase):
    """
    Por qué faltan los ríos de ANA (Piura sin lecturas nuevas desde las 03:00; lo último de ANA llegó a las 03:40):
    ANA respondió si el latido
    'ingesta' de las últimas LATIDO_VIEJO_H horas trae caudal o el relevo de ANA (latido 'ana') está fresco con
    esa misma ventana. Si no, se dice que no pudimos leer los datos de ANA (el relevo dejó de escribir: la falla es
    nuestra) o que ANA no responde.
    """
    # con la hora de la lectura de Piura y las palabras de la web (lib/zonaAhora.js titularCorto), aunque sea la más
    # nueva del país: la tarjeta dice la misma hora
    NO_LLEGAN = "No sabemos cómo están los ríos: no llegan mediciones de ANA de sus ríos desde las 03:00."
    NO_RESPONDE = "No sabemos cómo están los ríos: ANA no envía mediciones de sus ríos desde las 03:00."
    # el relevo se detuvo: el texto no dice "relevo" ni culpa a ANA, y la hora es la de lo último que llegó de ANA
    RELEVO_PARADO = "No sabemos cómo están los ríos: no pudimos leer los datos de ANA desde las 03:40."

    def texto(self, ingesta=None, relevo=None):
        """El texto de la falta de ANA en Piura con el latido 'ingesta' (cambios) y el del relevo (fila o None)."""
        latidos = _latidos(ingesta=ingesta or {})
        if relevo is not None:
            latidos.append(relevo)
        i = _insumos("Piura", caudales=CAUDALES_VIEJOS, ana=ANA_CAIDA, latidos=latidos)
        self.assertEqual((i["nivel"], [f["fuente"] for f in i["faltan"]]), ("sin_dato", ["ana"]))
        return i["faltan"][0]["texto"]

    def test_el_latido_del_relevo_se_lee_con_los_demas(self):
        self.assertIn("'ana'", tarea.SQL_LATIDOS)
        self.assertEqual(tarea.LATIDO_VIEJO_H, 2)

    def test_ingesta_al_dia_con_caudal(self):
        # el pedido de ayer falló pero el de hoy llegó completo: ANA respondió (antes se decía que no)
        al_dia = {"resumen": {"fallas": ["ana:2026-10-13"], "caudal": 140}}
        self.assertEqual(self.texto(al_dia), self.NO_LLEGAN)
        self.assertEqual(self.texto(al_dia, _latido_relevo(hace_min=3 * 60)), self.NO_LLEGAN)
        self.assertEqual(self.texto(al_dia, _latido_relevo(caudal=None, fallas=["ana:2026-10-14"])), self.NO_LLEGAN)

    def test_relevo_fresco(self):
        # la ingesta no consultó a ANA (caudal null con la marca 'ana'): lo dice el relevo
        for hace_min in (30, 100):      # 100 min: viejo para la ingesta (90) pero no para el titular (2 h)
            with self.subTest(hace_min=hace_min):
                self.assertEqual(self.texto({"resumen": LATIDO_INGESTA_SIN_ANA}, _latido_relevo(hace_min)),
                                 self.NO_LLEGAN)
        # con el relevo fresco no importa lo que diga la ingesta, ni que esté detenida
        self.assertEqual(self.texto(LATIDO_ANA_CAIDA, _latido_relevo()), self.NO_LLEGAN)
        self.assertEqual(self.texto({"ts": AHORA - timedelta(hours=5)}, _latido_relevo()), self.NO_LLEGAN)
        # el resumen puede llegar como texto
        relevo = _latido_relevo()
        self.assertEqual(self.texto(LATIDO_ANA_CAIDA, {**relevo, "resumen": json.dumps(relevo["resumen"])}),
                         self.NO_LLEGAN)

    def test_ingesta_sin_ana_y_sin_latido_del_relevo(self):
        # la marca 'ana' sola no dice que ANA no respondió; sin el latido del relevo no se sabe
        self.assertEqual(self.texto({"resumen": LATIDO_INGESTA_SIN_ANA}), self.NO_LLEGAN)

    def test_relevo_y_ingesta_detenidos(self):
        viejos = {"ts": AHORA - timedelta(hours=3), **LATIDO_ANA_CAIDA}
        self.assertEqual(self.texto(viejos, _latido_relevo(hace_min=3 * 60)), self.RELEVO_PARADO)
        self.assertEqual(self.texto({"ts": AHORA - timedelta(hours=3)}, _latido_relevo(hace_min=3 * 60)),
                         self.RELEVO_PARADO)

    def test_relevo_detenido_e_ingesta_sin_respuesta(self):
        # 3 h sin latido del relevo; la ingesta volvió a consultar a ANA y no le respondió (Railway, fuera de Perú)
        self.assertEqual(self.texto(LATIDO_ANA_CAIDA, _latido_relevo(hace_min=3 * 60)), self.RELEVO_PARADO)
        # justo pasadas las 2 h también
        self.assertEqual(self.texto(LATIDO_ANA_CAIDA, _latido_relevo(hace_min=121)), self.RELEVO_PARADO)

    def test_relevo_con_fallas(self):
        # el relevo corrió hace poco y ANA no le respondió
        caido = _latido_relevo(hace_min=20, caudal=None, alertas=None, fallas=["ana:2026-10-13", "ana:2026-10-14"],
                               fechas={"2026-10-13": "error", "2026-10-14": "error"})
        self.assertEqual(self.texto(LATIDO_ANA_CAIDA, caido), self.NO_RESPONDE)
        self.assertEqual(self.texto({"ts": AHORA - timedelta(hours=3)}, caido), self.NO_RESPONDE)
        self.assertEqual(self.texto({}, caido), self.NO_RESPONDE)
        # escribió pero con una fecha caída: no está fresco y dice que ANA falló
        a_medias = _latido_relevo(hace_min=20, fallas=["ana:2026-10-13"])
        self.assertEqual(self.texto({}, a_medias), self.NO_RESPONDE)

    def test_relevo_retirado_hace_tiempo_no_cuenta(self):
        # su último latido es de hace 3 días, mucho antes de lo último que llegó de ANA (03:40): ya no se usaba
        retirado = _latido_relevo(hace_min=3 * 24 * 60)
        self.assertEqual(self.texto(LATIDO_ANA_CAIDA, retirado), self.NO_RESPONDE)
        self.assertEqual(self.texto({}, retirado), self.NO_LLEGAN)
        self.assertEqual(self.texto({"ts": AHORA - timedelta(hours=3), **LATIDO_ANA_CAIDA}, retirado), self.NO_LLEGAN)

    def test_relevo_que_paro_poco_antes_de_lo_ultimo_de_ana(self):
        # lo último de ANA llegó a las 03:40. Un relevo que escribió hasta 2 h antes todavía la leía: se detuvo él.
        # Uno que paró antes ya no se usaba, y manda lo que dice la ingesta (aquí, que ANA no le respondió).
        for hace_min, esperado in ((260, self.RELEVO_PARADO),    # 02:40 en Lima, 1 h antes
                                   (320, self.RELEVO_PARADO),    # 01:40, justo 2 h antes
                                   (321, self.NO_RESPONDE),      # 01:39
                                   (330, self.NO_RESPONDE)):     # 01:30
            with self.subTest(hace_min=hace_min):
                self.assertEqual(self.texto(LATIDO_ANA_CAIDA, _latido_relevo(hace_min=hace_min)), esperado)

    def test_relevo_con_fallas_hasta_2_h(self):
        # el relevo corrió hace 100 min (más que los 90 de la ingesta, menos que las 2 h del titular) o justo 2 h y
        # ANA no le respondió: ANA no responde. Sin otra corrida pasadas las 2 h, el que se detuvo es el relevo.
        for hace_min, esperado in ((100, self.NO_RESPONDE), (120, self.NO_RESPONDE), (121, self.RELEVO_PARADO)):
            with self.subTest(hace_min=hace_min):
                caido = _latido_relevo(hace_min=hace_min, caudal=None, alertas=None, fallas=["ana:2026-10-14"])
                self.assertEqual(self.texto({}, caido), esperado)

    def test_ingesta_detenida_con_caudal_no_cuenta(self):
        # el caudal de la ingesta dice que ANA respondió solo si su latido es de las últimas 2 h: el de una ingesta
        # detenida hace 3 h no tapa al relevo detenido ni al relevo al que ANA no le responde
        vieja = {"ts": AHORA - timedelta(hours=3), "resumen": {"fallas": [], "caudal": 140}}
        self.assertEqual(self.texto(vieja, _latido_relevo(hace_min=3 * 60)), self.RELEVO_PARADO)
        caido = _latido_relevo(hace_min=20, caudal=None, alertas=None, fallas=["ana:2026-10-14"])
        self.assertEqual(self.texto(vieja, caido), self.NO_RESPONDE)
        # justo 2 h todavía cuenta; 2 h y 1 min ya no
        for hace_min, esperado in ((120, self.NO_LLEGAN), (121, self.RELEVO_PARADO)):
            with self.subTest(hace_min=hace_min):
                ingesta = {"ts": AHORA - timedelta(minutes=hace_min), "resumen": {"fallas": [], "caudal": 140}}
                self.assertEqual(self.texto(ingesta, _latido_relevo(hace_min=3 * 60)), esperado)

    def test_relevo_detenido_en_el_titular(self):
        # el relevo es nuestro worker en el Perú: el titular no dice "relevo" ni culpa a ANA, y su hora es la de lo
        # último que llegó de ANA (03:40), no la del último latido del relevo (04:00)
        latidos = _latidos(ingesta=LATIDO_ANA_CAIDA) + [_latido_relevo(hace_min=3 * 60)]
        i = _insumos("Piura", caudales=CAUDALES_VIEJOS, ana=ANA_CAIDA, latidos=latidos)
        titular, detalle = tarea.titular_reglas(i)
        self.assertIn(self.RELEVO_PARADO, titular)
        corto = tarea.titular_corto(i)
        self.assertEqual(corto, "Piura: ríos sin datos de ANA desde las 03:40; sin avisos de SENAMHI vigentes.")
        for texto in (titular, detalle, corto):
            self.assertNotIn("relevo", texto.lower())
            self.assertNotIn("04:00", texto)
        for texto in (titular, corto):
            self.assertEqual(tarea.validar(texto, i), texto)

    def test_sin_relevo_como_antes(self):
        self.assertEqual(self.texto(LATIDO_ANA_CAIDA), self.NO_RESPONDE)
        self.assertEqual(self.texto({}), self.NO_LLEGAN)
        self.assertEqual(self.texto({"ts": AHORA - timedelta(hours=3), **LATIDO_ANA_CAIDA}), self.NO_LLEGAN)

    def test_huella_estable(self):
        # el latido del relevo solo cambia los insumos si cambia lo que dice el texto
        base = _insumos("Piura", caudales=CAUDALES_VIEJOS, ana=ANA_CAIDA)
        for relevo in (_latido_relevo(), _latido_relevo(hace_min=100), _latido_relevo(hace_min=3 * 24 * 60)):
            con = _insumos("Piura", caudales=CAUDALES_VIEJOS, ana=ANA_CAIDA, latidos=_latidos() + [relevo])
            self.assertEqual(con["huella"], base["huella"])
        # con ANA al día el latido del relevo no se mira
        self.assertEqual(_insumos("Piura", latidos=_latidos() + [_latido_relevo(hace_min=3 * 60)])["huella"],
                         _insumos("Piura")["huella"])
        # el texto de la falta va en los insumos: con el relevo detenido cambia, y con él la huella, así el titular se
        # reescribe solo cuando cambia ese texto (sin subir VERSION_PLANTILLAS)
        parado = _insumos("Piura", caudales=CAUDALES_VIEJOS, ana=ANA_CAIDA,
                          latidos=_latidos() + [_latido_relevo(hace_min=3 * 60)])
        self.assertEqual(parado["faltan"][0]["texto"], self.RELEVO_PARADO)
        self.assertNotEqual(parado["huella"], base["huella"])


# Corte largo de ANA (como desde el 19 dic de 2026, cuando ANA dejó de responderle a Railway): la lectura más nueva
# del país es de las 23:30 del 12 oct (31 h y media antes de AHORA) y llegó a las 00:10 del 13 oct; la de Cajamarca
# es del 11 oct. caudal_actual ya está vacía y la ingesta sigue anotando que ANA no responde.
ANA_LARGA = [{"departamento": "CAJAMARCA", "ultima": "2026-10-11 18:00",
              "captura": datetime(2026, 10, 11, 23, 30, tzinfo=timezone.utc)},
             {"departamento": "PIURA", "ultima": "2026-10-12 23:30",
              "captura": datetime(2026, 10, 13, 5, 10, tzinfo=timezone.utc)}]


def _nota_larga(depto, dia="12 oct"):
    return f"No sabemos cómo están los ríos de {depto}: los caudales de ANA no llegan a SIFEC desde el {dia}."


class TestCorteLargoDeAna(unittest.TestCase):
    """
    Con la lectura de ANA más nueva del país de hace más de DIARIA_H horas el corte es largo: una sola nota, sin
    decir de quién es la falla y con una sola fecha (la de esa lectura), la misma frase que la web. Un corte más
    corto y el relevo detenido se dicen como siempre.
    """

    def larga(self, depto="Piura", **kw):
        kw = {"caudales": [], "ana": ANA_LARGA, "latidos": _latidos(ingesta=LATIDO_ANA_CAIDA), **kw}
        return _insumos(depto, **kw)

    def test_largo_pasadas_las_30_horas(self):
        # el mismo límite con el que deja de valer una lectura diaria (DIARIA_H; VENTANA_CON_DATO_H de lib/salud.js)
        self.assertEqual(tarea.DIARIA_H, 30)
        # la lectura más nueva del país tiene justo 30 h (01:00 del 13 oct en Lima): corte corto, con la hora de esa
        # lectura y las palabras de la web
        justo = [{**f, "ultima": "2026-10-13 01:00", "captura": datetime(2026, 10, 13, 6, 30, tzinfo=timezone.utc)}
                 for f in ANA_LARGA]
        [falta] = self.larga(ana=justo)["faltan"]
        self.assertEqual((falta["texto"], falta["corto"]), ("No sabemos cómo están los ríos: ANA no envía mediciones de sus "
                                                            "ríos desde ayer a la 01:00.", "ríos sin datos de ANA desde ayer a la 01:00"))
        # un minuto más: corte largo
        pasado = [{**f, "ultima": "2026-10-13 00:59"} for f in justo]
        i = self.larga(ana=pasado)
        self.assertEqual((i["faltan"][0]["texto"], i["faltan"][0]["corto"]),
                         (_nota_larga("Piura", "13 oct"), "ríos sin datos de ANA desde el 13 oct"))
        # solo cambian las palabras: el nivel es el mismo
        self.assertEqual((i["nivel"], self.larga(ana=justo)["nivel"]), ("sin_dato", "sin_dato"))

    def test_una_sola_vez_y_con_una_sola_fecha(self):
        # la fecha es la de la lectura más nueva del país (12 oct): ni la de su captura (13 oct) ni la última de
        # Cajamarca (11 oct). Primero va lo que explica el nivel y después, una vez, la nota de ANA
        for depto, alertas in (("Piura", []), ("Cajamarca", [AVISO, LLUVIA])):
            with self.subTest(depto=depto):
                i = self.larga(depto, alertas=alertas)
                titular, detalle = tarea.titular_reglas(i)
                corto = tarea.titular_corto(i)
                self.assertIn(_nota_larga(depto), titular)
                self.assertIn(_nota_larga(depto), detalle)
                self.assertIn("ríos sin datos de ANA desde el 12 oct", corto)
                for texto in (titular, detalle, corto):
                    self.assertEqual(len(re.findall(r"\bANA\b", texto)), 1, texto)
                    for nunca in ("respond", "SIFEC no pudo", "11 oct", "13 oct"):
                        self.assertNotIn(nunca, texto)
                self.assertTrue(titular.startswith(f"{depto}: "), titular)
                self.assertNotIn("no sabemos", titular)
                for texto in (titular, corto):
                    self.assertEqual(tarea.validar(texto, i), texto)
        self.assertEqual(tarea.titular_corto(self.larga()), "Piura: ríos sin datos de ANA desde el 12 oct; sin avisos de "
                                                            "SENAMHI vigentes.")

    def test_todo_el_pais_con_la_misma_fecha(self):
        ana = [{"departamento": d.upper(), "ultima": "2026-10-11 18:00", "captura": ANA_LARGA[0]["captura"]}
               for d in tarea.ZONAS if d not in ("Piura", "Callao")] + ANA_LARGA[1:]
        crudo = _crudo(alertas=[AVISO, LLUVIA], caudales=[], ana=ana, latidos=_latidos(ingesta=LATIDO_ANA_CAIDA))
        for depto in tarea.ZONAS:
            i = tarea.armar_insumos(depto, crudo, AHORA)
            textos = (*tarea.titular_reglas({**i, "huella": tarea.huella(i)}), tarea.titular_corto(i))
            for texto in textos:
                self.assertNotIn("respond", texto)
                self.assertLessEqual(len(re.findall(r"\bANA\b", texto)), 1, texto)
            if depto != "Callao":
                self.assertEqual([f["texto"] for f in i["faltan"]], [_nota_larga(depto)], depto)

    def test_con_la_hidrometria_de_senamhi_o_sin_nada_que_cubra_los_rios(self):
        # la red hidrométrica de SENAMHI toda en normal cubre los ríos (la regla de siempre): normal, y el titular no
        # nombra a ANA (la web dice la nota de ANA una vez)
        i = self.larga(hidro=[_hidro("SAUZAL", "Piura", "Piura", "normal")])
        self.assertEqual((i["nivel"], i["faltan"]), ("normal", []))
        for texto in (*tarea.titular_reglas(i), tarea.titular_corto(i)):
            self.assertNotRegex(texto, r"\bANA\b")
        # si marca algo no los cubre: la nota de ANA y lo que marca
        i = self.larga(hidro=[_hidro("PTE. SANCHEZ CERRO", "Piura", "Piura", "rojo")])
        self.assertEqual(i["nivel"], "sin_dato")
        self.assertEqual(i["faltan"][0]["texto"], _nota_larga("Piura") + " SENAMHI marca en rojo su estación Pte. Sanchez "
                                                                         "Cerro, del río Piura.")
        self.assertEqual(tarea.titular_corto(i), "Piura: ríos sin datos de ANA desde el 12 oct; SENAMHI marca en rojo el río "
                                                 "Piura.")
        # sin nada que los cubra no se sabe cómo están
        i = self.larga()
        self.assertEqual((i["nivel"], [f["texto"] for f in i["faltan"]]), ("sin_dato", [_nota_larga("Piura")]))

    def test_con_el_relevo_detenido_se_dice_como_siempre(self):
        # el relevo que leía ANA se detuvo poco después de lo último que llegó (la falla es de SIFEC): ese texto no cambia
        latidos = _latidos(ingesta=LATIDO_ANA_CAIDA) + [_latido_relevo(hace_min=30 * 60)]
        [falta] = self.larga(latidos=latidos)["faltan"]
        self.assertEqual((falta["texto"], falta["corto"]), ("No sabemos cómo están los ríos: no pudimos leer los datos de ANA "
                                                            "desde las 00:10 del 13 oct.",
                                                            "ríos sin datos de ANA desde las 00:10 del 13 oct"))

    def test_con_los_avisos_sin_leer_no_repite_el_departamento(self):
        # sin nada revisado la primera nota lleva 'Piura: ' delante: va la de los avisos, no la de ANA, que ya lo nombra
        viejo = {"ts": datetime(2026, 10, 14, 9, 0, tzinfo=timezone.utc), "resumen": {"fallas": []}}
        i = self.larga(lluvia=[], latidos=_latidos(ingesta=LATIDO_ANA_CAIDA, avisos=viejo))
        self.assertEqual([f["fuente"] for f in i["faltan"]], ["ana", "avisos"])
        titular, _ = tarea.titular_reglas(i)
        self.assertTrue(titular.startswith("Piura: no pudimos leer los avisos de SENAMHI desde las 04:00. "
                                           + _nota_larga("Piura")), titular)
        self.assertEqual(tarea.titular_corto(i), "Piura: ríos sin datos de ANA desde el 12 oct; avisos de SENAMHI sin leer "
                                                 "desde las 04:00.")
        # con otra nota primero que no nombra el departamento, como antes (corte corto)
        i = _insumos("Piura", caudales=CAUDALES_VIEJOS, ana=ANA_CAIDA, lluvia=[],
                     latidos=_latidos(ingesta=LATIDO_ANA_CAIDA, avisos=viejo))
        self.assertTrue(tarea.titular_reglas(i)[0].startswith("Piura: no sabemos cómo están los ríos: ANA no envía mediciones "
                                                              "de sus ríos desde las 03:00. No pudimos leer los avisos de SENAMHI"))

    def test_con_el_anio_si_la_lectura_es_de_otro_anio(self):
        # como las fechas de la web (lib/tiempo.js): visto desde enero, '19 dic 2026'; el año es el de Perú
        diecinueve = datetime(2026, 12, 19, 0, 0, tzinfo=tarea.HORA_PERU)
        self.assertEqual(tarea._dia_con_anio(diecinueve, datetime(2027, 1, 2, 17, 0, tzinfo=timezone.utc)), "19 dic 2026")
        self.assertEqual(tarea._dia_con_anio(diecinueve, datetime(2027, 1, 1, 3, 0, tzinfo=timezone.utc)), "19 dic")
        self.assertEqual(tarea._dia_con_anio(diecinueve, datetime(2026, 12, 22, 17, 0, tzinfo=timezone.utc)), "19 dic")
        ahora = datetime(2027, 1, 2, 17, 0, tzinfo=timezone.utc)
        ana = [{"departamento": "PIURA", "ultima": "2026-12-19 00:00", "captura": datetime(2026, 12, 19, 5, 30, tzinfo=timezone.utc)}]
        latidos = [{**l, "ts": ahora - timedelta(minutes=30)} for l in _latidos(ingesta=LATIDO_ANA_CAIDA)]
        i = tarea.armar_insumos("Piura", _crudo(caudales=[], ana=ana, latidos=latidos, enfen=None), ahora)
        i = {**i, "huella": tarea.huella(i)}
        self.assertEqual([(f["texto"], f["corto"]) for f in i["faltan"]],
                         [(_nota_larga("Piura", "19 dic 2026"), "ríos sin datos de ANA desde el 19 dic 2026")])
        titular = tarea.titular_reglas(i)[0]
        self.assertEqual(tarea.validar(titular, i), titular)


# ANA atrasada en el país (lo último llegó a las 03:40, con la lectura de Piura de las 03:00) y Cajamarca sin
# lecturas desde antes: la suya más nueva es del 12 oct a las 07:00, más de DIARIA_H horas antes de AHORA.
ANA_DEPTO_VIEJO = [{"departamento": "CAJAMARCA", "ultima": "2026-10-12 07:00", "captura": CAPTURA_VIEJA},
                   {"departamento": "PIURA", "ultima": "2026-10-14 03:00", "captura": CAPTURA_VIEJA}]
SIN_LECTOR = "no llegan mediciones de ANA de sus ríos"      # lib/zonaAhora.js SIN_LECTOR.depto
ANA_NO_ENVIA = "ANA no envía mediciones de sus ríos"


def _ana_cajamarca(ultima):
    """ANA_DEPTO_VIEJO con otra lectura más nueva de Cajamarca ('AAAA-MM-DD HH:MM', hora de Perú)."""
    return [{**ANA_DEPTO_VIEJO[0], "ultima": ultima}, ANA_DEPTO_VIEJO[1]]


class TestDepartamentoAtrasado(unittest.TestCase):
    """
    Con ANA atrasada en el país (más de FRESCO_H horas; en un corte largo, solo con el relevo detenido), cada
    departamento dice la fecha de su lectura más nueva, con las palabras y la forma de fecha de la web
    (lib/zonaAhora.js: 'En Cajamarca: no llegan mediciones de ANA de sus ríos desde el 12 oct.'; lib/tiempo.js
    desdeCuando), también el que tiene la lectura más nueva del país. Antes decía la hora de lo último que llegó al
    país ('desde las 03:40'), que no es la suya ni la de la tarjeta. Ningún nivel cambia.
    """

    def insumos(self, ana=ANA_DEPTO_VIEJO, depto="Cajamarca", **kw):
        kw = {"alertas": [], "caudales": CAUDALES_VIEJOS, "rios": [], **kw}
        return _insumos(depto, ana=ana, **kw)

    def texto(self, ana=ANA_DEPTO_VIEJO, **kw):
        [falta] = self.insumos(ana, **kw)["faltan"]
        self.assertEqual(falta["fuente"], "ana")
        return falta["texto"]

    def test_su_fecha_si_es_anterior_a_la_del_pais(self):
        # sin que nadie anote que ANA no respondió no se culpa a nadie; si la ingesta lo anotó, 'ANA no envía'
        for latidos, que in ((_latidos(), SIN_LECTOR), (_latidos(ingesta=LATIDO_ANA_CAIDA), ANA_NO_ENVIA)):
            with self.subTest(que=que):
                i = self.insumos(latidos=latidos)
                [falta] = i["faltan"]
                self.assertEqual((falta["texto"], falta["corto"], falta["afecta_nivel"]),
                                 (f"No sabemos cómo están los ríos: {que} desde el 12 oct.",
                                  "ríos sin datos de ANA desde el 12 oct", True))
                titular, detalle = tarea.titular_reglas(i)
                corto = tarea.titular_corto(i)
                self.assertIn(f"{que} desde el 12 oct.", titular)
                self.assertTrue(corto.startswith("Cajamarca: ríos sin datos de ANA desde el 12 oct"), corto)
                for texto in (titular, detalle, corto):
                    self.assertNotIn("03:40", texto)        # la hora de lo último que llegó al país no es la suya
                    self.assertNotIn("responde", texto)
                    self.assertNotIn("normal", texto.lower())
                for texto in (titular, corto):
                    self.assertEqual(tarea.validar(texto, i), texto)

    def test_ningun_nivel_cambia(self):
        # el nivel y las fuentes que faltan son los mismos que con la lectura de Cajamarca igual a la del país
        rojo = [_hidro("CHILETE", "Jequetepeque", "Cajamarca", "rojo")]
        for kw in ({}, {"alertas": [AVISO]}, {"alertas": [AVISO, CAUDAL_ALERTA, LLUVIA], "rios": RIOS}, {"rios": RIOS},
                   {"hidro": rojo}, {"latidos": _latidos(ingesta=LATIDO_ANA_CAIDA)}):
            with self.subTest(kw=sorted(kw)):
                viejo, igual = self.insumos(**kw), self.insumos(ANA_CAIDA, **kw)
                self.assertEqual((viejo["nivel"], [(f["fuente"], f["afecta_nivel"]) for f in viejo["faltan"]]),
                                 (igual["nivel"], [(f["fuente"], f["afecta_nivel"]) for f in igual["faltan"]]))
                self.assertIn("desde el 12 oct", viejo["faltan"][0]["texto"])
                self.assertIn("desde las 03:00", igual["faltan"][0]["texto"])
        # lo que marca la hidrometría de SENAMHI va después, como siempre
        self.assertEqual(self.texto(hidro=rojo), f"No sabemos cómo están los ríos: {SIN_LECTOR} desde el 12 oct. SENAMHI "
                                                 "marca en rojo su estación Chilete, del río Jequetepeque.")

    def test_igual_a_la_del_pais_tambien_la_suya(self):
        # Piura tiene la lectura más nueva del país (03:00): también su hora y las palabras de la web, como la tarjeta
        # ('En Piura: ANA no envía mediciones de sus ríos desde las 03:00.'), no la de lo último que llegó (03:40)
        self.assertEqual(self.texto(depto="Piura"), f"No sabemos cómo están los ríos: {SIN_LECTOR} desde las 03:00.")
        self.assertEqual(self.texto(depto="Piura", latidos=_latidos(ingesta=LATIDO_ANA_CAIDA)),
                         f"No sabemos cómo están los ríos: {ANA_NO_ENVIA} desde las 03:00.")
        self.assertEqual(self.texto(_ana_cajamarca("2026-10-14 03:00")), f"No sabemos cómo están los ríos: {SIN_LECTOR} "
                                                                         "desde las 03:00.")
        # un minuto antes que la del país, lo mismo: no hay un borde en el que cambien las palabras
        self.assertEqual(self.texto(_ana_cajamarca("2026-10-14 02:59")), f"No sabemos cómo están los ríos: {SIN_LECTOR} "
                                                                         "desde las 02:59.")
        for texto in (self.texto(depto="Piura"), self.texto(_ana_cajamarca("2026-10-14 03:00"))):
            self.assertNotIn("03:40", texto)
            self.assertNotIn("responde", texto)

    def test_la_forma_de_fecha_de_la_web(self):
        # lib/tiempo.js desdeCuando: hoy 'las 02:59' ('la 01:05' a la una), ayer 'ayer a las 18:09', antes 'el 12 oct'
        for ultima, cuando in (("2026-10-14 02:59", "desde las 02:59"), ("2026-10-14 00:30", "desde las 00:30"),
                               ("2026-10-14 01:05", "desde la 01:05"), ("2026-10-13 23:30", "desde ayer a las 23:30"),
                               ("2026-10-13 01:00", "desde ayer a la 01:00"), ("2026-10-13 00:00", "desde ayer a las 00:00"),
                               ("2026-10-12 23:59", "desde el 12 oct"), ("2026-10-02 10:00", "desde el 2 oct"),
                               ("2025-12-30 08:00", "desde el 30 dic 2025")):
            with self.subTest(ultima=ultima):
                i = self.insumos(_ana_cajamarca(ultima))
                [falta] = i["faltan"]
                self.assertEqual((falta["texto"], falta["corto"]), (f"No sabemos cómo están los ríos: {SIN_LECTOR} {cuando}.",
                                                                    f"ríos sin datos de ANA {cuando}"))
                for texto in (tarea.titular_reglas(i)[0], tarea.titular_corto(i)):
                    self.assertEqual(tarea.validar(texto, i), texto)

    def test_hoy_y_ayer_son_de_peru(self):
        peru = tarea.HORA_PERU
        # 22:00 del 14 oct en Lima (03:00 del 15 en UTC): sigue siendo el 14
        ahora = datetime(2026, 10, 15, 3, 0, tzinfo=timezone.utc)
        self.assertEqual(tarea._desde_cuando(datetime(2026, 10, 14, 6, 0, tzinfo=peru), ahora), "desde las 06:00")
        self.assertEqual(tarea._desde_cuando(datetime(2026, 10, 13, 23, 0, tzinfo=peru), ahora), "desde ayer a las 23:00")
        # la hora en UTC se pasa a la de Perú: 04:30 del 14 en UTC son las 23:30 del 13 en Lima
        self.assertEqual(tarea._desde_cuando(datetime(2026, 10, 14, 4, 30, tzinfo=timezone.utc), AHORA),
                         "desde ayer a las 23:30")
        # el año, el de Perú: visto desde el 1 de enero en Lima, el 31 dic es ayer y el 30 dic es del año pasado
        ahora = datetime(2027, 1, 1, 17, 0, tzinfo=timezone.utc)
        self.assertEqual(tarea._desde_cuando(datetime(2026, 12, 31, 18, 9, tzinfo=peru), ahora), "desde ayer a las 18:09")
        self.assertEqual(tarea._desde_cuando(datetime(2026, 12, 30, 18, 9, tzinfo=peru), ahora), "desde el 30 dic 2026")
        # todavía el 31 dic en Lima (03:00 del 1 de enero en UTC)
        ahora = datetime(2027, 1, 1, 3, 0, tzinfo=timezone.utc)
        self.assertEqual(tarea._desde_cuando(datetime(2026, 12, 30, 18, 9, tzinfo=peru), ahora), "desde ayer a las 18:09")
        self.assertEqual(tarea._desde_cuando(datetime(2026, 12, 29, 18, 9, tzinfo=peru), ahora), "desde el 29 dic")

    def test_con_el_relevo_detenido(self):
        # el relevo se detuvo hace 3 h (04:00 en Lima): si Cajamarca tenía datos entonces, la falla es nuestra y se dice
        # como siempre, con la hora de lo último que llegó al país (la web: "SIFEC no actualiza los ríos de ANA")
        parado = _latidos(ingesta=LATIDO_ANA_CAIDA) + [_latido_relevo(hace_min=3 * 60)]
        relevo_parado = "No sabemos cómo están los ríos: no pudimos leer los datos de ANA desde las 03:40."
        self.assertEqual(self.texto(_ana_cajamarca("2026-10-13 18:09"), latidos=parado), relevo_parado)
        self.assertEqual(self.texto(depto="Piura", latidos=parado), relevo_parado)
        # si ya no los tenía DIARIA_H horas antes de que se detuviera, no es por el relevo (yaSinDato de la web): su
        # fecha, con lo que anotó la ingesta
        self.assertEqual(self.texto(latidos=parado), f"No sabemos cómo están los ríos: {ANA_NO_ENVIA} desde el 12 oct.")
        for ingesta in ({}, {"resumen": LATIDO_INGESTA_SIN_ANA}):
            with self.subTest(ingesta=ingesta):
                latidos = _latidos(ingesta=ingesta) + [_latido_relevo(hace_min=3 * 60)]
                self.assertEqual(self.texto(latidos=latidos), f"No sabemos cómo están los ríos: {SIN_LECTOR} desde el 12 oct.")
        # justo DIARIA_H horas antes de que se detuviera (22:00 del 12 oct) todavía es el relevo; un minuto antes, no
        self.assertEqual(self.texto(_ana_cajamarca("2026-10-12 22:00"), latidos=parado), relevo_parado)
        self.assertEqual(self.texto(_ana_cajamarca("2026-10-12 21:59"), latidos=parado),
                         f"No sabemos cómo están los ríos: {ANA_NO_ENVIA} desde el 12 oct.")

    def test_corte_largo_con_el_relevo_detenido(self):
        # con el relevo detenido no hay nota de corte largo (la web: lib/salud.js anaEnCorteLargo). El departamento que
        # ya no tenía datos cuando se detuvo (Cajamarca, del 11 oct; el relevo paró a la 01:00 del 13) lleva su fecha
        latidos = _latidos(ingesta=LATIDO_ANA_CAIDA) + [_latido_relevo(hace_min=30 * 60)]
        i = self.insumos(ANA_LARGA, caudales=[], latidos=latidos)
        self.assertEqual([(f["texto"], f["corto"]) for f in i["faltan"]],
                         [(f"No sabemos cómo están los ríos: {ANA_NO_ENVIA} desde el 11 oct.",
                           "ríos sin datos de ANA desde el 11 oct")])
        for texto in (*tarea.titular_reglas(i), tarea.titular_corto(i)):
            self.assertNotIn("SIFEC", texto)
            self.assertNotIn("12 oct", texto)
        # Piura tenía datos: la falla es nuestra, como siempre
        [falta] = self.insumos(ANA_LARGA, depto="Piura", caudales=[], latidos=latidos)["faltan"]
        self.assertEqual(falta["texto"], "No sabemos cómo están los ríos: no pudimos leer los datos de ANA desde las 00:10 "
                                         "del 13 oct.")
        # sin el relevo detenido, la nota del corte largo con la fecha del país, como antes
        i = self.insumos(ANA_LARGA, caudales=[], latidos=_latidos(ingesta=LATIDO_ANA_CAIDA))
        self.assertEqual([f["texto"] for f in i["faltan"]], [_nota_larga("Cajamarca")])

    def test_huella(self):
        # el texto de la falta va en los insumos: cambia la huella (el titular se reescribe una vez) y después se queda
        # mientras el texto sea el mismo, aunque cambie cuándo se detuvo el relevo
        base = self.insumos()
        self.assertNotEqual(base["huella"], self.insumos(_ana_cajamarca("2026-10-14 03:00"))["huella"])
        crudo = _crudo(alertas=[], caudales=CAUDALES_VIEJOS, rios=[], ana=ANA_DEPTO_VIEJO)
        despues = tarea.armar_insumos("Cajamarca", crudo, AHORA + timedelta(minutes=40))
        self.assertEqual((despues["faltan"], tarea.huella(despues)), (base["faltan"], base["huella"]))
        relevos = [self.insumos(latidos=_latidos() + [_latido_relevo(hace_min=m)]) for m in (3 * 60, 5 * 60)]
        self.assertEqual(relevos[0]["faltan"], relevos[1]["faltan"])
        self.assertEqual(relevos[0]["huella"], relevos[1]["huella"])



# ---------------------------------------------------------------------------------------
# El relevo comunitario de ANA (los teléfonos con la app SIFEC)
# ---------------------------------------------------------------------------------------
def _latido_comunidad(hace_min=30, al_dia_min=None, **cambios):
    """Fila del latido 'ana' que escribe el relevo comunitario (relevo_comunidad.actualizar) hace `hace_min` min,
    con lo último que mandaron dos redes hace `al_dia_min` (por defecto, a la misma hora)."""
    al_dia_en = (AHORA - timedelta(minutes=hace_min if al_dia_min is None else al_dia_min)).isoformat()
    extra = {"fuente": "comunidad", "al_dia_en": al_dia_en, "confirmadas": {"2026-10-13": 120, "2026-10-14": 98}}
    return _latido_relevo(hace_min, **{**extra, **cambios})


def _latido_telefonos(hace_min=5, sin_telefonos=True, **cambios):
    """Fila del latido 'ana_comunidad' (la tarea del relevo comunitario, cada 10 min) de hace `hace_min` min."""
    resumen = {"salto": None, "sin_telefonos": sin_telefonos, "caudal": None, "alertas": None, "fallas": [],
               "avisos": [], **cambios}
    return {"servicio": "ana_comunidad", "ts": (AHORA - timedelta(minutes=hace_min)).isoformat(), "resumen": resumen}


# la ingesta que no consultó a ANA porque el latido del relevo comunitario estaba fresco
LATIDO_INGESTA_CON_COMUNIDAD = {**LATIDO_INGESTA_SIN_ANA,
                                "ana": {"relevo": "sifec-railway", "ts": "2026-10-14T11:00:00+00:00",
                                        "fuente": "comunidad"}}


class TestRelevoComunitario(unittest.TestCase):
    """
    El latido 'ana' del relevo comunitario (resumen.fuente 'comunidad'), al día desde su al_dia_en (lo último que
    mandaron dos redes), no desde la corrida. Fresco, ANA respondió, como con el relevo de siempre. Viejo cuando
    todavía era el que la leía: si la tarea dice hace poco (latido 'ana_comunidad') que faltan teléfonos, el texto
    dice que ningún teléfono con la app SIFEC confirma los caudales de ANA, desde lo último que llegó (nunca
    "relevo" ni una PC); si no (la tarea no corre, el buzón se llenó, los teléfonos no coinciden), la falla es
    nuestra, como con el relevo detenido. Cuenta como el relevo detenido para los departamentos atrasados y el
    corte largo. Con una corrida de las últimas 2 h que no lo dejó fresco (una fecha sin bastantes teléfonos), los
    teléfonos la están leyendo: no se culpa a ANA.
    """
    NO_LLEGAN = TestAnaRespondio.NO_LLEGAN
    NO_RESPONDE = TestAnaRespondio.NO_RESPONDE
    SIN_TELEFONOS = ("No sabemos cómo están los ríos: ningún teléfono con la app SIFEC confirma los caudales de ANA "
                     "desde las 03:40.")
    DETENIDO = "No sabemos cómo están los ríos: no pudimos leer los datos de ANA desde las 03:40."

    def texto(self, ingesta=None, relevo=None, depto="Piura", ana=ANA_CAIDA, telefonos="faltan"):
        """El texto de la falta de ANA con el latido 'ingesta' (cambios), el del relevo (fila o None) y el de la
        tarea del relevo comunitario (por defecto, reciente y diciendo que faltan teléfonos; None: sin él)."""
        latidos = _latidos(ingesta=ingesta or {})
        if relevo is not None:
            latidos.append(relevo)
        if telefonos is not None:
            latidos.append(_latido_telefonos() if telefonos == "faltan" else telefonos)
        i = _insumos(depto, caudales=CAUDALES_VIEJOS, ana=ana, latidos=latidos, alertas=[], rios=[])
        self.assertEqual((i["nivel"], [f["fuente"] for f in i["faltan"]]), ("sin_dato", ["ana"]))
        return i["faltan"][0]["texto"]

    def test_constantes(self):
        from backend.ingesta import relevo_comunidad
        self.assertEqual(tarea.FUENTE_COMUNIDAD, relevo_comunidad.FUENTE)
        self.assertEqual(tarea.SIN_TELEFONOS, "ningún teléfono con la app SIFEC confirma los caudales de ANA")
        self.assertEqual(tarea.RELEVO_PARADO, (tarea.RELEVO_DETENIDO, tarea.SIN_TELEFONOS))

    def test_fresco_es_ana_al_dia(self):
        for ingesta in ({"resumen": LATIDO_INGESTA_CON_COMUNIDAD}, LATIDO_ANA_CAIDA, {}):
            for hace_min in (10, 120):
                with self.subTest(ingesta=ingesta, hace_min=hace_min):
                    self.assertEqual(self.texto(ingesta, _latido_comunidad(hace_min)), self.NO_LLEGAN)

    def test_parado_ningun_telefono_confirma(self):
        # pasadas las 2 h sin que escriba (los teléfonos dejaron de mandar el reporte de hoy): da igual que la
        # ingesta haya vuelto a pedir a ANA y no le haya respondido
        for ingesta in (LATIDO_ANA_CAIDA, {}, {"resumen": LATIDO_INGESTA_CON_COMUNIDAD},
                        {"ts": AHORA - timedelta(hours=3), **LATIDO_ANA_CAIDA}):
            for hace_min in (121, 3 * 60, 320):      # 320 min: justo 2 h antes de lo último que llegó (03:40)
                with self.subTest(ingesta=ingesta, hace_min=hace_min):
                    self.assertEqual(self.texto(ingesta, _latido_comunidad(hace_min)), self.SIN_TELEFONOS)

    def test_parado_por_otra_causa_la_falla_es_nuestra(self):
        # sin el latido de la tarea, con uno viejo (la tarea no corre), o con uno que no dice que falten teléfonos
        # (el buzón se llenó, los teléfonos mandan pero no coinciden): no se culpa a los teléfonos
        for telefonos in (None, _latido_telefonos(hace_min=31), _latido_telefonos(sin_telefonos=False),
                          _latido_telefonos(sin_telefonos=False, fallas=["buzon_lleno"])):
            with self.subTest(telefonos=telefonos):
                self.assertEqual(self.texto(LATIDO_ANA_CAIDA, _latido_comunidad(3 * 60), telefonos=telefonos),
                                 self.DETENIDO)
        # el de la tarea solo cuenta con el relevo comunitario: con el de siempre, como siempre
        self.assertEqual(self.texto(LATIDO_ANA_CAIDA, _latido_relevo(3 * 60)), self.DETENIDO)

    def test_al_dia_desde_lo_ultimo_que_mandaron_dos_redes(self):
        # la tarea escribió hace 10 min, pero lo último que mandaron dos redes es de hace 2 h y 1 min: ya no está al
        # día (antes se esperaban otras 2 h desde la corrida)
        self.assertEqual(self.texto(LATIDO_ANA_CAIDA, _latido_comunidad(10, al_dia_min=121)), self.SIN_TELEFONOS)
        self.assertEqual(self.texto(LATIDO_ANA_CAIDA, _latido_comunidad(10, al_dia_min=119)), self.NO_LLEGAN)
        # sin al_dia_en (un latido de antes), desde la corrida
        sin_al_dia = _latido_comunidad(10)
        del sin_al_dia["resumen"]["al_dia_en"]
        self.assertEqual(self.texto(LATIDO_ANA_CAIDA, sin_al_dia), self.NO_LLEGAN)

    def test_la_linea_de_fuentes_dice_que_llegan_por_los_telefonos(self):
        latidos = _latidos(ingesta=LATIDO_ANA_CAIDA) + [_latido_comunidad(20)]
        i = _insumos(latidos=latidos)
        self.assertTrue(i["horas"].get("caudal_telefonos"))
        self.assertIn("(llegan desde teléfonos con la app SIFEC)", tarea._frase_fuentes(i))
        # con la ingesta leyendo ANA directo, o el relevo de siempre, no
        directa = {"resumen": {"fallas": [], "caudal": 120, "alertas": 1}}   # la ingesta leyó ANA directo
        for otros in (_latidos(ingesta=directa) + [_latido_comunidad(20)],
                      _latidos(ingesta=LATIDO_ANA_CAIDA) + [_latido_relevo(20)],
                      _latidos(ingesta=LATIDO_ANA_CAIDA) + [_latido_comunidad(10, al_dia_min=125)]):
            with self.subTest(latidos=otros[-1]):
                i = _insumos(latidos=otros)
                self.assertNotIn("caudal_telefonos", i["horas"])
                self.assertNotIn("teléfonos", tarea._frase_fuentes(i))
        # va fuera de la huella: no hace redactar de nuevo
        self.assertEqual(_insumos(latidos=latidos)["huella"],
                         _insumos(latidos=_latidos(ingesta=LATIDO_ANA_CAIDA) + [_latido_relevo(20)])["huella"])

    def test_reciente_con_una_fecha_sin_telefonos_no_culpa_a_ana(self):
        # escribió hace 20 min con el reporte de ayer sin bastantes teléfonos: no está fresco, pero ANA responde
        a_medias = _latido_comunidad(hace_min=20, fallas=["ana:2026-10-13"],
                                     fechas={"2026-10-13": "error", "2026-10-14": "completo"})
        for ingesta in (LATIDO_ANA_CAIDA, {}):
            with self.subTest(ingesta=ingesta):
                self.assertEqual(self.texto(ingesta, a_medias), self.NO_LLEGAN)
        # el relevo de siempre con la misma falla sí dice que ANA no respondió
        self.assertEqual(self.texto({}, _latido_relevo(hace_min=20, fallas=["ana:2026-10-13"])), self.NO_RESPONDE)
        # pasadas las 2 h, ningún teléfono confirma
        viejo = _latido_comunidad(hace_min=121, fallas=["ana:2026-10-13"])
        self.assertEqual(self.texto(LATIDO_ANA_CAIDA, viejo), self.SIN_TELEFONOS)

    def test_con_el_reporte_de_hoy_vacio_no_se_culpa_a_nadie(self):
        # de madrugada ANA todavía no trae nada de hoy: los teléfonos mandan el reporte vacío y la tarea lo dice
        # (hoy_vacio). Que el relevo no esté al día no es de SIFEC ni de los teléfonos, y ANA no dejó de
        # responder: el texto no culpa a nadie (antes, pasadas 2 h, "no pudimos leer los datos de ANA")
        vacio = _latido_telefonos(sin_telefonos=False, hoy_vacio=True)
        for ingesta in (LATIDO_ANA_CAIDA, {}):
            for hace_min in (10, 3 * 60, 320):
                with self.subTest(ingesta=ingesta, hace_min=hace_min):
                    self.assertEqual(self.texto(ingesta, _latido_comunidad(hace_min), telefonos=vacio), self.NO_LLEGAN)
        # con la tarea vieja o sin decirlo así, como siempre
        for telefonos in (_latido_telefonos(hace_min=31, sin_telefonos=False, hoy_vacio=True),
                          _latido_telefonos(sin_telefonos=False, hoy_vacio="sí"),
                          _latido_telefonos(sin_telefonos=False, hoy_vacio=False)):
            with self.subTest(telefonos=telefonos):
                self.assertEqual(self.texto(LATIDO_ANA_CAIDA, _latido_comunidad(3 * 60), telefonos=telefonos),
                                 self.DETENIDO)
        # el de la PC del Perú, como siempre
        self.assertEqual(self.texto(LATIDO_ANA_CAIDA, _latido_relevo(3 * 60), telefonos=vacio), self.DETENIDO)

    def test_estaciones_con_otros_niveles_de_alerta(self):
        # dos redes mandan otros niveles de alerta para una estación de Piura (ANA se los cambió o alguien quiere
        # dejarla sin dato): la tarea la deja sin dato y la nombra (resumen.umbrales). El titular de Piura lo dice
        # y Piura no queda en "normal" por sus demás estaciones (antes su alerta se borraba por vieja y Piura
        # quedaba en calma); el de Cajamarca no la nombra
        sin_dato = _caudal("Puente Sanchez Cerro", "Piura", "PIURA", None, 1300.0, 1900.0)
        caudales = [*CAUDALES, sin_dato]
        latidos = _latidos() + [_latido_telefonos(sin_telefonos=False, umbrales=["Puente Sanchez Cerro (Piura)"])]
        i = _insumos("Piura", caudales=caudales, latidos=latidos, alertas=[], rios=[])
        self.assertEqual(i["nivel"], "sin_dato")
        self.assertEqual(i["faltan"], [{
            "fuente": "ana_umbrales", "afecta_nivel": True,
            "texto": "No sabemos cómo está la estación Puente Sanchez Cerro (río Piura): llegan otros niveles de alerta "
                     "que los que SIFEC conoce y hay que revisarlos.",
            "corto": "estación Puente Sanchez Cerro sin datos"}])
        titular, detalle = tarea.titular_reglas(i)
        corto = tarea.titular_corto(i)
        self.assertIn(i["faltan"][0]["texto"], titular)
        self.assertIn(i["faltan"][0]["texto"], detalle)
        self.assertIn("estación Puente Sanchez Cerro sin datos", corto)
        for texto in (titular, corto):
            self.assertEqual(tarea.validar(texto, i), texto)
            self.assertNotIn("normal", texto.lower())
        # lo revisado sigue diciéndose en el detalle: su otra estación con nivel de alerta no lo pasa
        self.assertIn("su río con nivel de alerta de ANA no lo pasa", detalle)
        # dos de Piura y una de otro departamento: una sola falta con las dos
        otra = _caudal("El Ciruelo", "Chira", "PIURA", None, 800.0, 1000.0)
        latidos2 = _latidos() + [_latido_telefonos(sin_telefonos=False, umbrales=[
            "Chilete (Jequetepeque)", "El Ciruelo (Chira)", "Puente Sanchez Cerro (Piura)"])]
        [falta] = _insumos("Piura", caudales=[*caudales, otra], latidos=latidos2, alertas=[], rios=[])["faltan"]
        self.assertEqual((falta["texto"], falta["corto"]), (
            "No sabemos cómo están las estaciones El Ciruelo (río Chira) y Puente Sanchez Cerro (río Piura): llegan "
            "otros niveles de alerta que los que SIFEC conoce y hay que revisarlos.", "2 estaciones sin datos"))
        # en Cajamarca, solo la suya; con la tarea vieja o sin la lista, nada
        c = _insumos("Cajamarca", caudales=[*caudales, otra], latidos=latidos2)
        self.assertEqual([f["texto"] for f in c["faltan"] if f["fuente"] == "ana_umbrales"],
                         ["No sabemos cómo está la estación Chilete (río Jequetepeque): llegan otros niveles de alerta "
                          "que los que SIFEC conoce y hay que revisarlos."])
        for telefonos in (_latido_telefonos(hace_min=31, sin_telefonos=False, umbrales=["Puente Sanchez Cerro (Piura)"]),
                          _latido_telefonos(sin_telefonos=False, umbrales="Puente Sanchez Cerro (Piura)"),
                          _latido_telefonos(sin_telefonos=False)):
            with self.subTest(telefonos=telefonos):
                i = _insumos("Piura", caudales=caudales, latidos=_latidos() + [telefonos], alertas=[], rios=[])
                self.assertEqual((i["nivel"], i["faltan"]), ("normal", []))

    def test_retirado_hace_tiempo_no_cuenta(self):
        # su último latido es de mucho antes de lo último que llegó de ANA: manda lo que dice la ingesta
        retirado = _latido_comunidad(hace_min=3 * 24 * 60)
        self.assertEqual(self.texto(LATIDO_ANA_CAIDA, retirado), self.NO_RESPONDE)
        self.assertEqual(self.texto({}, retirado), self.NO_LLEGAN)
        self.assertEqual(self.texto(LATIDO_ANA_CAIDA, _latido_comunidad(hace_min=321)), self.NO_RESPONDE)

    def test_en_el_titular_y_el_corto(self):
        latidos = _latidos(ingesta=LATIDO_ANA_CAIDA) + [_latido_comunidad(hace_min=3 * 60), _latido_telefonos()]
        i = _insumos("Piura", caudales=CAUDALES_VIEJOS, ana=ANA_CAIDA, latidos=latidos)
        titular, detalle = tarea.titular_reglas(i)
        corto = tarea.titular_corto(i)
        self.assertIn(self.SIN_TELEFONOS, titular)
        self.assertIn(self.SIN_TELEFONOS, detalle)
        self.assertEqual(corto, "Piura: ríos sin datos de ANA desde las 03:40; sin avisos de SENAMHI vigentes.")
        for texto in (titular, detalle, corto):
            for nunca in ("relevo", " pc", "computadora", "no pudimos", "responde", "servidor", "normal"):
                self.assertNotIn(nunca, texto.lower())
            self.assertNotIn("04:00", texto)             # la hora de su último latido no es la de lo último que llegó
        for texto in (titular, corto):
            self.assertEqual(tarea.validar(texto, i), texto)

    def test_departamento_atrasado(self):
        # como con el relevo detenido: si Cajamarca tenía datos cuando paró, va la hora de lo último que llegó al
        # país con sus palabras; si ya no los tenía DIARIA_H horas antes, su fecha con lo que anotó la ingesta
        parado = [_latido_comunidad(hace_min=3 * 60)]
        self.assertEqual(self.texto(LATIDO_ANA_CAIDA, parado[0], "Cajamarca", _ana_cajamarca("2026-10-13 18:09")),
                         self.SIN_TELEFONOS)
        self.assertEqual(self.texto(LATIDO_ANA_CAIDA, parado[0], "Cajamarca", ANA_DEPTO_VIEJO),
                         f"No sabemos cómo están los ríos: {ANA_NO_ENVIA} desde el 12 oct.")
        self.assertEqual(self.texto({}, parado[0], "Cajamarca", ANA_DEPTO_VIEJO),
                         f"No sabemos cómo están los ríos: {SIN_LECTOR} desde el 12 oct.")

    def test_corte_largo(self):
        # sin la nota del corte largo, como con el relevo detenido: Piura tenía datos cuando paró (00:10 del 13 oct)
        latidos = _latidos(ingesta=LATIDO_ANA_CAIDA) + [_latido_comunidad(hace_min=30 * 60), _latido_telefonos()]
        [falta] = _insumos("Piura", caudales=[], ana=ANA_LARGA, latidos=latidos)["faltan"]
        self.assertEqual((falta["texto"], falta["corto"]),
                         ("No sabemos cómo están los ríos: ningún teléfono con la app SIFEC confirma los caudales de "
                          "ANA desde las 00:10 del 13 oct.", "ríos sin datos de ANA desde las 00:10 del 13 oct"))
        # Cajamarca ya no tenía datos cuando paró: su fecha, con lo que anotó la ingesta
        [falta] = _insumos("Cajamarca", caudales=[], ana=ANA_LARGA, latidos=latidos, alertas=[], rios=[])["faltan"]
        self.assertEqual(falta["texto"], f"No sabemos cómo están los ríos: {ANA_NO_ENVIA} desde el 11 oct.")

    def test_huella(self):
        # el texto de la falta va en los insumos: cambia la huella cuando cambia el texto y no mientras siga igual
        base = _insumos("Piura", caudales=CAUDALES_VIEJOS, ana=ANA_CAIDA)
        parados = [_insumos("Piura", caudales=CAUDALES_VIEJOS, ana=ANA_CAIDA,
                            latidos=_latidos() + [_latido_comunidad(hace_min=m), _latido_telefonos()])
                   for m in (3 * 60, 5 * 60)]
        self.assertEqual(parados[0]["faltan"][0]["texto"], self.SIN_TELEFONOS)
        self.assertEqual(parados[0]["huella"], parados[1]["huella"])
        self.assertNotEqual(parados[0]["huella"], base["huella"])
        fresco = _insumos("Piura", caudales=CAUDALES_VIEJOS, ana=ANA_CAIDA, latidos=_latidos() + [_latido_comunidad()])
        self.assertEqual(fresco["huella"], base["huella"])


# ---------------------------------------------------------------------------------------
# Lecturas de ANA que mandaron teléfonos con la app SIFEC (caudal_actual.origen 'comunidad' y las alertas que
# escribe el relevo comunitario, con guardar.DETALLE_COMUNIDAD): nunca "según ANA" a secas
# ---------------------------------------------------------------------------------------
TELEFONOS = "según lo que teléfonos con la app SIFEC leyeron de ANA"
TELEFONOS_CORTO = "según lo que teléfonos leyeron de ANA"


def _por_telefonos(alerta, detalle=DETALLE_COMUNIDAD):
    """La alerta de un río como la escribe el relevo comunitario (guardar.escribir_ana con comunidad)."""
    return {**alerta, "detalle": alerta["detalle"] + detalle}


def _mashcon(valor, origen="comunidad"):
    """La lectura del río vigilado (Mashcón: nivel de alerta 1,5 m y de emergencia 2 m), con su origen."""
    c = _caudal("Mashcón", "Mashcon", "Cajamarca", valor, 1.5, 2.0, unidad="m", hora="05:00")
    return {**c, "origen": origen}


class TestLecturasDeTelefonos(unittest.TestCase):
    """
    Lo que SIFEC dice de una lectura de ANA que mandaron teléfonos con la app SIFEC (el relevo comunitario) nombra
    a los teléfonos: SIFEC no la leyó de ANA. El río vigilado, por el origen de su lectura en caudal_actual; los
    ríos en crecida y los muy bajos, por el detalle de su alerta. Sin origen (ANA directo, o caudal_actual todavía
    sin esa columna), como siempre: "según ANA".
    """

    def assertSinSegunAna(self, *textos):
        for texto in textos:
            self.assertNotIn("según ANA", texto)

    def assertValida(self, i):
        titular, detalle = tarea.titular_reglas(i)
        corto = tarea.titular_corto(i)
        self.assertEqual(tarea.validar(titular, i), titular)
        self.assertEqual(tarea.validar(corto, i), corto)
        self.assertLessEqual(len(corto), tarea.MAX_CORTO, corto)
        return titular, detalle, corto

    def test_constantes(self):
        self.assertEqual((tarea.SEGUN_ANA, tarea.SEGUN_TELEFONOS, tarea.SEGUN_TELEFONOS_CORTO),
                         ("según ANA", TELEFONOS, TELEFONOS_CORTO))
        self.assertEqual(tarea.DETALLE_COMUNIDAD, DETALLE_COMUNIDAD)
        # el modelo sabe que no puede atribuirle a ANA a secas lo que leyeron los teléfonos
        self.assertIn("teléfonos con la app SIFEC", tarea.SISTEMA)

    def test_la_consulta_trae_el_origen_aunque_falte_la_columna(self):
        # to_jsonb: sin la migración del relevo comunitario, caudal_actual no tiene origen y sale null (no falla)
        self.assertEqual(_columnas(tarea.SQL_CAUDAL)[-1], "origen")
        self.assertIn("to_jsonb(c) ->> 'origen' as origen", tarea.SQL_CAUDAL)
        self.assertTrue(tarea.SQL_CAUDAL.endswith(" from caudal_actual c"))

    def test_rio_en_crecida(self):
        i = _insumos(alertas=(AVISO, _por_telefonos(CAUDAL_ALERTA), LLUVIA))
        self.assertIs(i["rios_crecida"][0]["telefonos"], True)
        titular, detalle, corto = self.assertValida(i)
        self.assertTrue(titular.startswith(f"Cajamarca: aviso naranja de SENAMHI por lluvias, 1 río en alerta {TELEFONOS} y "
                                           "lluvia por encima de la referencia de SENAMHI en 1 estación."), titular)
        self.assertIn(f"1 río en alerta {TELEFONOS}", detalle)
        # en el corto (el cuerpo del push) entra igual que con "según ANA": no se pierde el río
        self.assertEqual(corto, f"Cajamarca: aviso naranja de SENAMHI por lluvias y 1 río en alerta {TELEFONOS_CORTO}.")
        self.assertIn(f"Río que pasó su nivel de alerta {TELEFONOS} (Chilete (Jequetepeque)): ", tarea.hechos(i))
        self.assertSinSegunAna(titular, detalle, corto, tarea.hechos(i))
        # ANA directo: como siempre, y sin la marca en los insumos (la misma huella de antes)
        i = _insumos()
        self.assertNotIn("telefonos", i["rios_crecida"][0])
        self.assertIn("1 río en alerta según ANA", tarea.titular_reglas(i)[0])
        self.assertEqual(tarea.titular_corto(i), "Cajamarca: aviso naranja de SENAMHI por lluvias y 1 río en alerta según ANA.")

    def test_lo_que_dice_un_solo_telefono_se_ve_igual_y_queda_por_confirmar(self):
        # el río sube el nivel y el titular lo cuenta igual que con dos teléfonos; nivel_confirmado es el nivel sin él
        # (el avisador espera), y no va si es el mismo o si lo confirmaron: la huella de los demás no cambia
        dos = _insumos(alertas=(AVISO_AMARILLO, _por_telefonos(CAUDAL_ALERTA)))
        uno = _insumos(alertas=(AVISO_AMARILLO, _por_telefonos(CAUDAL_ALERTA, DETALLE_UN_TELEFONO)))
        self.assertEqual((uno["nivel"], uno["nivel_confirmado"], dos["nivel"]), ("alerta", "aviso", "alerta"))
        self.assertNotIn("nivel_confirmado", dos)
        self.assertIs(uno["rios_crecida"][0]["telefonos"], True)
        self.assertEqual(self.assertValida(uno), self.assertValida(dos))
        i = _insumos(alertas=(AVISO, _por_telefonos(CAUDAL_ALERTA, DETALLE_UN_TELEFONO)))
        self.assertEqual((i["nivel"], "nivel_confirmado" in i), ("alerta", False))
        # el río vigilado lee la misma estación en caudal_actual: tampoco cuenta para lo confirmado
        sin_otras = [{**RIOS[0], "avisos_lluvia": []}]
        mashcon = {**CAUDAL_ALERTA, "referencia": "Mashcón (Mashcon)", "nivel": "emergencia"}
        for detalle, confirmado in ((DETALLE_UN_TELEFONO, "normal"), (DETALLE_COMUNIDAD, None)):
            with self.subTest(confirmado=confirmado):
                i = _insumos(alertas=[_por_telefonos(mashcon, detalle)], caudales=[_mashcon(2.1)], rios=sin_otras)
                self.assertEqual((i["nivel"], i["rio_vigilado"]["nivel"], i.get("nivel_confirmado")),
                                 ("emergencia", "emergencia", confirmado))

    def test_rio_lejos_de_la_ciudad(self):
        i = _insumos("Ucayali", alertas=[_por_telefonos(ATALAYA)])
        km = i["rios_crecida"][0]["km"]
        titular, detalle, corto = self.assertValida(i)
        # la fuente va al final: "leyeron de ANA en Atalaya" diría que los teléfonos estaban en Atalaya
        self.assertTrue(titular.startswith(f"Ucayali: río Ucayali en alerta en Atalaya, a {km} km de Pucallpa, {TELEFONOS}."),
                        titular)
        self.assertEqual(corto, f"Ucayali: río Ucayali en alerta, a {km} km de Pucallpa, {TELEFONOS_CORTO}.")
        self.assertSinSegunAna(titular, detalle, corto, tarea.hechos(i))
        dos = [_por_telefonos(ATALAYA), _por_telefonos({**ATALAYA, "referencia": "Puerto Breu (Yurúa)"})]
        i = _insumos("Ucayali", alertas=dos)
        self.assertIn(f"2 ríos en alerta en otras partes de Ucayali, {TELEFONOS}", tarea.titular_reglas(i)[0])
        self.assertIn(f"2 ríos en alerta en otras partes de Ucayali, {TELEFONOS_CORTO}", tarea.titular_corto(i))
        # uno de los dos llegó desde teléfonos: en la duda, no se dice que SIFEC los leyó de ANA
        i = _insumos("Ucayali", alertas=[ATALAYA, dos[1]])
        self.assertIn(f"2 ríos en alerta en otras partes de Ucayali, {TELEFONOS}", tarea.titular_reglas(i)[0])

    def test_rio_muy_bajo(self):
        i = _insumos("Loreto", alertas=[_por_telefonos(NIVEL_BAJO)])
        self.assertIs(i["rios_bajos"][0]["telefonos"], True)
        titular, detalle, corto = self.assertValida(i)
        self.assertTrue(titular.startswith(f"Loreto: 1 río muy bajo {TELEFONOS}."), titular)
        self.assertIn(f"1 río muy bajo {TELEFONOS_CORTO}", corto)
        self.assertIn(f"Río muy bajo (vaciante) {TELEFONOS} (Santa María de Nanay (Nanay)): ", tarea.hechos(i))
        self.assertSinSegunAna(titular, detalle, corto, tarea.hechos(i))
        self.assertNotIn("telefonos", _insumos("Loreto", alertas=[NIVEL_BAJO])["rios_bajos"][0])

    def test_rio_vigilado(self):
        sin_otras = [{**RIOS[0], "avisos_lluvia": []}]
        casos = (
            (2.1, "emergencia", f"pasó su nivel de emergencia {TELEFONOS}: lleva 2,1 m y el nivel de emergencia es 2 m",
             f"Río Mashcón pasó su nivel de emergencia {TELEFONOS_CORTO}"),
            (1.7, "alerta", f"pasó su nivel de alerta {TELEFONOS}: lleva 1,7 m y el nivel de alerta es 1,5 m",
             f"Río Mashcón pasó su nivel de alerta {TELEFONOS_CORTO}"),
            (1.2, "atentos", f"está cerca de su nivel de alerta {TELEFONOS} (lleva 1,2 m; el nivel de alerta de ANA es "
                             "1,5 m; 'cerca' es un criterio de SIFEC)",
             f"Río Mashcón está cerca de su nivel de alerta {TELEFONOS_CORTO}"),
        )
        for valor, nivel, senal, rio_corto in casos:
            with self.subTest(nivel=nivel):
                i = _insumos(alertas=[], caudales=[_mashcon(valor)], rios=sin_otras)
                rio = i["rio_vigilado"]
                self.assertEqual((rio["nivel"], rio["senales"], rio.get("telefonos")), (nivel, [senal], True))
                titular, detalle, corto = self.assertValida(i)
                self.assertTrue(titular.startswith(f"Cajamarca: Río Mashcón {senal}."), titular)
                self.assertEqual(corto, f"Cajamarca: {rio_corto}.")
                self.assertIn(f"Río vigilado Río Mashcón: nivel {nivel}: {senal}", tarea.hechos(i))
                self.assertSinSegunAna(titular, detalle, corto, tarea.hechos(i))
        # con una alerta de menor nivel, su frase va primero también en el corto
        i = _insumos(alertas=[AVISO_AMARILLO], caudales=[_mashcon(2.1)], rios=sin_otras)
        self.assertTrue(tarea.titular_corto(i).startswith(f"Cajamarca: Río Mashcón pasó su nivel de emergencia {TELEFONOS_CORTO}"))
        # ANA directo (origen null o caudal_actual sin la columna): como siempre, y la misma huella de antes
        for c in (_mashcon(1.7, origen=None), _caudal("Mashcón", "Mashcon", "Cajamarca", 1.7, 1.5, 2.0, unidad="m",
                                                      hora="05:00")):
            with self.subTest(c=c):
                rio = _insumos(alertas=[], caudales=[c], rios=sin_otras)["rio_vigilado"]
                self.assertEqual(rio["senales"], ["pasó su nivel de alerta según ANA: lleva 1,7 m y el nivel de alerta es 1,5 m"])
                self.assertNotIn("telefonos", rio)
        # tranquilo según los teléfonos: sin señal del río, nada que nombrar
        rio = _insumos(alertas=[], caudales=[_mashcon(0.13)], rios=sin_otras)["rio_vigilado"]
        self.assertEqual((rio["nivel"], rio["senales"]), ("sin_senales", []))
        self.assertNotIn("telefonos", rio)

    def test_el_modelo_no_puede_decir_segun_ana(self):
        i = _insumos(alertas=(AVISO, _por_telefonos(CAUDAL_ALERTA), LLUVIA))
        for texto in ("Cajamarca: aviso naranja de SENAMHI por lluvias y 1 río en alerta según ANA.",
                      "Cajamarca: aviso naranja de SENAMHI por lluvias y 1 río en alerta según ANA, leído por teléfonos.",
                      "Cajamarca: aviso naranja de SENAMHI por lluvias y 1 río en alerta (ANA)."):
            with self.subTest(texto=texto), self.assertRaises(tarea.RespuestaInvalida) as ctx:
                tarea.validar(texto, i)
            self.assertIn("teléfonos", str(ctx.exception))
        bien = f"Cajamarca: aviso naranja de SENAMHI por lluvias y 1 río en alerta {TELEFONOS}."
        self.assertEqual(tarea.validar(bien, i), bien)
        # el río vigilado de los teléfonos, igual
        i = _insumos(alertas=[], caudales=[_mashcon(1.7)], rios=[{**RIOS[0], "avisos_lluvia": []}])
        with self.assertRaises(tarea.RespuestaInvalida):
            tarea.validar("Cajamarca: el río Mashcón pasó su nivel de alerta según ANA.", i)
        # con ANA directo, sí
        texto = "Cajamarca: aviso naranja de SENAMHI por lluvias y 1 río en alerta según ANA."
        self.assertEqual(tarea.validar(texto, _insumos()), texto)


# ---------------------------------------------------------------------------------------
# El Callao: la lluvia medida cerca, en Lima
# ---------------------------------------------------------------------------------------
LLUVIA_CAMPO_DE_MARTE = {"tipo": "lluvia", "referencia": "CAMPO DE MARTE@-12.0706,-77.0433", "zona": "Lima", "nivel": "aviso",
                         "detalle": "En Campo de Marte llovió 3.2 mm en la hora que terminó a las 06:00 (referencia de "
                                    "SENAMHI: 2 mm)", "valor": 3.2, "umbral": 2.0, "ventana_h": 1, "ts": TS,
                         "lat": -12.0706, "lon": -77.0433, "hasta": None, "cobertura": None, "en_capital": None}


class TestLoRevisado(unittest.TestCase):
    def test_no_dice_que_nada_pasa_si_una_lectura_pasa_sin_alerta(self):
        # Chilete en 80 m³/s (alerta de ANA: 70) y Chota GORE con 12.4 mm (referencia: 10) sin alerta vigente
        # (por ejemplo, alerts.py tomó la lluvia por dudosa): no se dice que nada pasa su nivel o su referencia
        i = _insumos(alertas=[], rios=[])
        self.assertEqual((i["rios"]["pasan_su_nivel"], i["lluvia"]["pasan_referencia"]), (1, 1))
        titular, _ = tarea.titular_reglas(i)
        self.assertTrue(titular.startswith("Cajamarca: sin avisos de SENAMHI vigentes."), titular)
        self.assertNotIn("lo pasa", titular)
        self.assertNotIn("no pasa", titular)
        self.assertEqual(tarea.titular_corto(i), "Cajamarca: sin avisos de SENAMHI vigentes.")

    def test_sin_nada_que_pase_lo_dice(self):
        i = _insumos(alertas=[], rios=[], caudales=CAUDALES_BAJOS, lluvia=LLUVIA_SECA)
        self.assertTrue(tarea.titular_reglas(i)[0].startswith(
            "Cajamarca: sin avisos de SENAMHI; ninguno de sus 2 ríos con nivel de alerta de ANA lo pasa, y ninguna de sus "
            "2 estaciones de lluvia con dato reciente pasa la referencia de SENAMHI."))
        self.assertEqual(tarea.titular_corto(i), "Cajamarca: sin avisos de SENAMHI; 2 ríos de ANA y 2 estaciones de lluvia "
                                                 "sin pasar su nivel.")


class TestCallao(unittest.TestCase):
    def test_lluvia_medida_cerca_del_callao(self):
        i = _insumos("Callao", alertas=[LLUVIA_CAMPO_DE_MARTE])
        self.assertEqual((i["nivel"], i["etiqueta"]), ("aviso", "Atentos a la lluvia"))
        titular, _ = tarea.titular_reglas(i)
        self.assertTrue(titular.startswith("Callao: lluvia por encima de la referencia de SENAMHI en 1 estación cerca del "
                                           "Callao."), titular)
        self.assertEqual(tarea.validar(titular, i), titular)
        self.assertIn("Estación de SENAMHI cerca del Callao que midió más lluvia que su referencia", tarea.hechos(i))
        # Lima la cuenta como propia, sin "cerca del Callao"
        lima = _insumos("Lima", alertas=[LLUVIA_CAMPO_DE_MARTE])
        self.assertEqual(lima["nivel"], "aviso")
        self.assertNotIn("Callao", tarea.titular_reglas(lima)[0])

    def test_lluvia_lejos_del_callao_no_cuenta(self):
        chosica = {**LLUVIA_CAMPO_DE_MARTE, "referencia": "CHOSICA@-11.93,-76.69", "lat": -11.9300, "lon": -76.6900}
        self.assertEqual(_insumos("Callao", alertas=[chosica])["nivel"], "sin_dato")

    def test_estaciones_de_lluvia_cercanas(self):
        cerca = {**_lluvia("CAMPO DE MARTE", "LIMA", 0.0), "lat": -12.0706, "lon": -77.0433}
        lejos = {**_lluvia("CHOSICA", "LIMA", 0.0), "lat": -11.9300, "lon": -76.6900}
        i = _insumos("Callao", alertas=[], lluvia=[cerca, lejos])
        self.assertEqual((i["nivel"], i["lluvia"]["estaciones"], i["lluvia"].get("cercanas")), ("normal", 1, True))
        titular, detalle = tarea.titular_reglas(i)
        self.assertTrue(titular.startswith("Callao: sin avisos de SENAMHI; la estación de lluvia cercana con dato reciente "
                                           "no pasa la referencia de SENAMHI."), titular)
        self.assertEqual(tarea.titular_corto(i), "Callao: sin avisos de SENAMHI; la estación de lluvia cercana no pasa la "
                                                 "referencia de SENAMHI.")
        self.assertIn("En la última hora no llovió en la estación de SENAMHI cercana con dato.", detalle)
        self.assertIn("estaciones de Lima a menos de 15 km del Callao", tarea.hechos(i))
        # una estación a más de 15 km no es del Callao
        self.assertEqual(_insumos("Callao", alertas=[], lluvia=[lejos])["nivel"], "sin_dato")


# ---------------------------------------------------------------------------------------
# Previsión: los días que vienen de un aviso no cuentan para el nivel de ahora
# ---------------------------------------------------------------------------------------
DOMINGO = datetime(2026, 10, 18, 5, 0, tzinfo=timezone.utc)       # 00:00 del domingo 18 en Lima


def _proxima(nivel="emergencia", desde=DOMINGO, cobertura=0.1, en_capital=False, referencia="SENAMHI aviso 522"):
    return {"tipo": "aviso", "referencia": referencia, "zona": "Cajamarca", "nivel": nivel,
            "detalle": "Lluvias de fuerte intensidad en la sierra norte, del 16 al 18 oct", "desde": desde,
            "hasta": desde + timedelta(days=1), "cobertura": cobertura, "en_capital": en_capital}


# Cajamarca sin nada vigente: sus ríos y estaciones de lluvia están por debajo de su nivel y su referencia
CAUDALES_BAJOS = [_caudal("Chilete", "Jequetepeque", "CAJAMARCA", 30.0, 70.0, 120.0),
                  _caudal("Mashcón", "Mashcon", "Cajamarca", 0.13, 1.5, 2.0, unidad="m", hora="05:00")]
LLUVIA_SECA = [_lluvia("CHOTA GORE", "CAJAMARCA", 0.0), _lluvia("WEBERBAUER", "Cajamarca", 0.0)]


class TestPrevision(unittest.TestCase):
    def test_un_dia_que_viene_se_dice_con_su_dia(self):
        i = _insumos(alertas=[], rios=[], caudales=CAUDALES_BAJOS, lluvia=LLUVIA_SECA, proximas=[_proxima()])
        self.assertEqual(i["nivel"], "normal")                          # el nivel es el de ahora
        p = i["prevision"]
        self.assertEqual((p["texto"], p["nivel"], p["nivel_oficial"], p["clave"], p["dia_texto"]),
                         ("SENAMHI prevé lluvias de nivel rojo el domingo 18 en parte de Cajamarca", "aviso", "emergencia",
                          "SENAMHI aviso 522|2026-10-18|aviso", "domingo 18"))
        titular, detalle = tarea.titular_reglas(i)
        # sin alertas, lo revisado sin novedad cede su lugar a la previsión (sigue en el detalle)
        self.assertTrue(titular.startswith("Cajamarca: sin avisos de SENAMHI vigentes ahora. SENAMHI prevé lluvias de nivel "
                                           "rojo el domingo 18 en parte de Cajamarca."), titular)
        self.assertIn("ninguno de sus 2 ríos con nivel de alerta de ANA lo pasa", detalle)
        corto = tarea.titular_corto(i)
        self.assertEqual(corto, "Cajamarca: SENAMHI prevé lluvias de nivel rojo el domingo 18 en parte de Cajamarca.")
        for texto in (titular, corto):
            self.assertEqual(tarea.validar(texto, i), texto)
        self.assertIn("Previsión de SENAMHI para un día que viene (todavía no vale): SENAMHI prevé lluvias de nivel rojo el "
                      "domingo 18 en parte de Cajamarca", tarea.hechos(i))

    def test_que_sube_a_alerta_o_emergencia(self):
        i = _insumos(alertas=[AVISO_AMARILLO], rios=[], proximas=[_proxima(en_capital=True)])
        self.assertEqual(i["nivel"], "aviso")
        p = i["prevision"]
        self.assertEqual((p["nivel"], p["color"], p["parcial"], p["texto"]),
                         ("emergencia", "rojo", False, "SENAMHI prevé lluvias de nivel rojo el domingo 18"))
        titular, _ = tarea.titular_reglas(i)
        self.assertTrue(titular.startswith("Cajamarca: aviso amarillo de SENAMHI por lluvias. SENAMHI prevé lluvias de nivel "
                                           "rojo el domingo 18."), titular)
        corto = tarea.titular_corto(i)
        self.assertEqual(corto, "Cajamarca: aviso amarillo de SENAMHI por lluvias; SENAMHI prevé lluvias de nivel rojo el "
                                "domingo 18.")
        for texto in (titular, corto):
            self.assertEqual(tarea.validar(texto, i), texto)

    def test_naranja_entero_con_rojo_en_parte(self):
        filas = [_proxima("alerta", en_capital=True), _proxima("emergencia", cobertura=0.1, en_capital=False)]
        p = _insumos(alertas=[], rios=[], proximas=filas)["prevision"]
        self.assertEqual((p["nivel"], p["texto"]),
                         ("alerta", "SENAMHI prevé lluvias de nivel naranja el domingo 18 (rojo en parte de Cajamarca)"))

    def test_no_si_no_sube_el_nivel(self):
        self.assertIsNone(_insumos(rios=[], proximas=[_proxima("alerta", en_capital=True)])["prevision"])   # ya en alerta
        self.assertIsNone(_insumos(alertas=[AVISO_AMARILLO], rios=[], proximas=[_proxima()])["prevision"])  # rojo en parte = aviso
        otra_zona = {**_proxima(en_capital=True), "zona": "Piura"}
        self.assertIsNone(_insumos(alertas=[], rios=[], proximas=[otra_zona])["prevision"])

    def test_el_mas_alto_y_el_mas_cercano(self):
        proximas = [_proxima("alerta", en_capital=True, referencia="SENAMHI aviso 530"),
                    _proxima(desde=DOMINGO + timedelta(days=1), en_capital=True),
                    _proxima(desde=DOMINGO - timedelta(days=1), en_capital=True)]
        p = _insumos(alertas=[], rios=[], proximas=proximas)["prevision"]
        self.assertEqual((p["dia_texto"], p["nivel"], p["clave"]),
                         ("sábado 17", "emergencia", "SENAMHI aviso 522|2026-10-17|emergencia"))

    def test_la_primera_subida_puede_no_ser_la_mas_alta(self):
        # naranja el sábado y rojo el domingo: se anuncia el rojo y push.py retiene la bajada con el naranja
        sabado = DOMINGO - timedelta(days=1)
        p = _insumos(alertas=[], rios=[], proximas=[
            _proxima(en_capital=True), _proxima("alerta", desde=sabado, en_capital=True)])["prevision"]
        self.assertEqual((p["dia"], p["nivel"]), ("2026-10-18", "emergencia"))
        self.assertEqual(p["primera_subida"], {"dia": "2026-10-17", "nivel": "alerta", "desde": sabado.isoformat()})
        # el mismo día gana el más alto; con un solo día es la previsión misma
        p = _insumos(alertas=[], rios=[], proximas=[
            _proxima("alerta", en_capital=True, referencia="SENAMHI aviso 530"), _proxima(en_capital=True)])["prevision"]
        self.assertEqual((p["primera_subida"]["dia"], p["primera_subida"]["nivel"]), ("2026-10-18", "emergencia"))

    def test_sin_subida_a_alerta_no_hay_primera_subida(self):
        # un rojo en parte del departamento cuenta como aviso: hay previsión, pero no retiene nada
        p = _insumos(alertas=[], rios=[], proximas=[_proxima()])["prevision"]
        self.assertEqual((p["nivel"], p["primera_subida"]), ("aviso", None))

    def test_lo_que_ya_empezo_no_es_prevision(self):
        self.assertIsNone(_insumos(alertas=[], rios=[], proximas=[_proxima(desde=AHORA - timedelta(hours=1))])["prevision"])

    def test_cambia_la_huella(self):
        a = _insumos(alertas=[], rios=[])
        b = _insumos(alertas=[], rios=[], proximas=[_proxima()])
        self.assertNotEqual(a["huella"], b["huella"])

    def test_la_lectura_trae_solo_dias_que_vienen(self):
        for parte in ("from alerta where vigente and tipo = 'aviso'", "desde > now()", "desde <= now() + interval '3 days'"):
            self.assertIn(parte, tarea.SQL_PROXIMAS)
        for columna in ("hasta", "cobertura", "en_capital", "lat", "lon"):
            self.assertIn(columna, tarea.SQL_ALERTAS)


# ---------------------------------------------------------------------------------------
# Plantillas, carrera entre workers y lecturas
# ---------------------------------------------------------------------------------------
class TestHuellaYCarrera(unittest.TestCase):
    def test_la_version_de_las_plantillas_entra_en_la_huella(self):
        a = tarea.armar_insumos("Cajamarca", _crudo(), AHORA)
        with mock.patch.object(tarea, "VERSION_PLANTILLAS", tarea.VERSION_PLANTILLAS + 1):
            b = tarea.armar_insumos("Cajamarca", _crudo(), AHORA)
        self.assertNotEqual(tarea.huella(a), tarea.huella(b))
        # un titular guardado sin la versión (los que todavía dicen SIMPAC) se vuelve a escribir
        viejo = {k: v for k, v in a.items() if k != "plantillas"}
        self.assertNotEqual(tarea.huella(viejo), tarea.huella(a))

    def test_una_lectura_vieja_no_pisa_una_nueva(self):
        self.assertIn("where titular_zona.revisado_en <= excluded.revisado_en", tarea.SQL_TITULAR)
        self.assertNotIn("now()", tarea.SQL_TITULAR)
        self.assertIn("revisado_en = %(leido_en)s", tarea.SQL_SIN_CAMBIO)
        self.assertIn("and revisado_en <= %(leido_en)s and insumos->>'huella' = %(huella)s", tarea.SQL_SIN_CAMBIO)

    def test_lee_la_vista_de_hidrometria_solo_si_existe(self):
        for hidro, esperado in ((None, False), ([], True)):
            conn = _Conexion(_crudo(hidro=hidro))

            @contextmanager
            def falso_conectar():
                yield conn

            with mock.patch.object(tarea, "conectar", falso_conectar):
                crudo = tarea.leer_crudo()
            self.assertEqual(tarea.SQL_HIDRO in [s for s, _ in conn.registro], esperado)
            self.assertEqual(crudo["leido_en"], AHORA)
            for clave in ("latidos", "ana", "proximas"):
                self.assertIn(clave, crudo)


class TestTareaCarrera(unittest.TestCase):
    def setUp(self):
        logging.disable(logging.ERROR)
        self.addCleanup(logging.disable, logging.NOTSET)

    def test_revisado_en_es_la_hora_de_la_lectura_y_no_hay_candado_durante_el_modelo(self):
        conn = _Conexion()
        api = _Api()

        def abrir(pedido, timeout=None):
            conn.registro.append(("API", None))
            return api(pedido, timeout)

        @contextmanager
        def falso_conectar():
            yield conn

        ajustes = types.SimpleNamespace(llm_key="sk", llm_modelo=MODELO)
        with mock.patch.object(tarea, "conectar", falso_conectar), mock.patch.object(tarea, "ajustes", lambda: ajustes):
            resumen = tarea.actualizar(AHORA + timedelta(minutes=2), abrir=abrir)
        [filas] = conn.params(tarea.SQL_TITULAR)
        self.assertEqual(len(filas), 25)
        self.assertTrue(all(f["leido_en"] == AHORA for f in filas))      # now() de la lectura, no la hora de escribir
        sentencias = [s for s, _ in conn.registro]
        ultima_llamada = max(k for k, s in enumerate(sentencias) if s == "API")
        self.assertLess(ultima_llamada, sentencias.index(tarea.SQL_CANDADO))
        self.assertEqual(resumen["faltan"], [])

    def test_el_relevo_de_ana_en_la_corrida_completa(self):
        # la ingesta no consultó a ANA porque el relevo está fresco: el latido 'ana' se lee con los demás y el
        # titular no dice que ANA no responde (antes, caudal null en la ingesta bastaba para decirlo)
        latidos = _latidos(ingesta={"resumen": LATIDO_INGESTA_SIN_ANA}) + [_latido_relevo(hace_min=30)]
        conn = _Conexion(_crudo(caudales=CAUDALES_VIEJOS, ana=ANA_CAIDA, latidos=latidos))

        @contextmanager
        def falso_conectar():
            yield conn

        ajustes = types.SimpleNamespace(llm_key="", llm_modelo=MODELO)
        with mock.patch.object(tarea, "conectar", falso_conectar), mock.patch.object(tarea, "ajustes", lambda: ajustes):
            tarea.actualizar(AHORA)
        [filas] = conn.params(tarea.SQL_TITULAR)
        piura = next(f for f in filas if f["departamento"] == "Piura")
        [falta] = json.loads(piura["insumos"])["faltan"]
        self.assertEqual(falta["texto"], "No sabemos cómo están los ríos: no llegan mediciones de ANA de sus ríos desde las 03:00.")

    def test_fuentes_que_faltan_en_el_latido(self):
        conn = _Conexion(_crudo(caudales=CAUDALES_VIEJOS, ana=ANA_CAIDA))

        @contextmanager
        def falso_conectar():
            yield conn

        ajustes = types.SimpleNamespace(llm_key="", llm_modelo=MODELO)
        with mock.patch.object(tarea, "conectar", falso_conectar), mock.patch.object(tarea, "ajustes", lambda: ajustes):
            resumen = tarea.actualizar(AHORA)
        self.assertEqual(resumen["faltan"], ["ana"])
        [filas] = conn.params(tarea.SQL_TITULAR)
        piura = next(f for f in filas if f["departamento"] == "Piura")
        self.assertEqual(piura["nivel"], "sin_dato")
        self.assertEqual([f["fuente"] for f in json.loads(piura["insumos"])["faltan"]], ["ana"])


if __name__ == "__main__":
    unittest.main()
