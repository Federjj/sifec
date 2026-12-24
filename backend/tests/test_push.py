"""
Tarea 'push' (backend/ingesta/push.py): la decisión de enviar o no con historias de niveles, el
armado del mensaje y los temas, el token OAuth2 (con la firma simulada), los errores HTTP de FCM
simulados y la corrida completa con la BD simulada. Sin red, sin psycopg ni google-auth: solo
librería estándar. Nada se envía nunca sin credenciales.

También: la baja a AVISO separada de la calma, la bajada retenida por una previsión cercana (también
con un aviso que escala, por prevision.primera_subida), de emergencia a alerta con el rojo de vuelta
mañana, y la línea base que se rehace sin enviar la primera vez que corren las reglas nuevas
(VERSION_PUSH), con las zonas que no pudo juzgar (rebase_pendiente).
"""
import base64
import io
import json
import logging
import re
import types
import unittest
import urllib.error
from contextlib import contextmanager
from datetime import datetime, timedelta, timezone
from unittest import mock

from backend.ingesta import push as tarea
from backend.ingesta.guardar import SQL_LATIDO

AHORA = datetime(2026, 10, 20, 12, 0, tzinfo=timezone.utc)      # 07:00 del 20-10 en Lima
GENERADO = datetime(2026, 10, 20, 11, 30, tzinfo=timezone.utc)
INFO = {"type": "service_account", "project_id": "appsimpac", "client_email": "fcm@appsimpac.iam.gserviceaccount.com",
        "private_key": "-----BEGIN PRIVATE KEY-----\nSIMULADA\n-----END PRIVATE KEY-----\n",
        "token_uri": "https://oauth2.googleapis.com/token"}
TOKEN_OK = {"access_token": "ya29.simulado", "expires_in": 3599, "token_type": "Bearer"}


def _titular(depto, nivel, corto=None, titular=None, revisado_en=GENERADO, faltan=(), prevision=None):
    return {"departamento": depto, "nivel": nivel,
            "titular_corto": corto if corto is not None else f"{depto}: 2 avisos de SENAMHI por lluvias (el más alto, naranja).",
            "titular": titular or f"{depto}: titular largo con El Niño.", "generado_en": GENERADO,
            "revisado_en": revisado_en, "faltan": list(faltan) if faltan is not None else None, "prevision": prevision}


def _previo(zona, nivel, titular=None, mensaje_id=None, pendiente=None, pendiente_desde=None, prevision=None):
    return {"zona": zona, "nivel": nivel, "titular": titular, "enviado_en": None, "mensaje_id": mensaje_id,
            "prevision": prevision, "prevision_en": None, "pendiente": pendiente, "pendiente_desde": pendiente_desde}


# previsión del titular (insumos.prevision): el domingo 25 un aviso sube Cajamarca a emergencia
PREVISION = {"clave": "SENAMHI aviso 522|2026-10-25|emergencia", "referencia": "SENAMHI aviso 522", "dia": "2026-10-25",
             "dia_texto": "domingo 25", "nivel": "emergencia", "nivel_oficial": "emergencia", "color": "rojo",
             "color_max": "rojo", "parcial": False, "texto": "SENAMHI prevé lluvias de nivel rojo el domingo 25",
             "detalle": "Lluvias de fuerte intensidad en la sierra norte, del 23 al 25 oct"}
FALTA_ANA = {"fuente": "ana", "afecta_nivel": True, "texto": "No sabemos cómo están los ríos: ANA no responde desde las 03:40.",
             "corto": "ríos sin datos de ANA desde las 03:40"}
# el naranja de mañana (miércoles 21): empieza a las 00:00 de Lima, 17 h después de AHORA (07:00 del 20 en Lima)
NARANJA_MANANA = {**PREVISION, "clave": "SENAMHI aviso 522|2026-10-21|alerta", "dia": "2026-10-21",
                  "dia_texto": "miércoles 21", "nivel": "alerta", "nivel_oficial": "alerta", "color": "naranja",
                  "color_max": "naranja", "texto": "SENAMHI prevé lluvias de nivel naranja el miércoles 21"}
# el mismo naranja pasado mañana (jueves 22): empieza 41 h después, fuera de RETENER_H
NARANJA_PASADO = {**NARANJA_MANANA, "clave": "SENAMHI aviso 522|2026-10-22|alerta", "dia": "2026-10-22",
                  "dia_texto": "jueves 22", "texto": "SENAMHI prevé lluvias de nivel naranja el jueves 22"}
# el rojo de mañana (miércoles 21) y el de pasado mañana (jueves 22)
ROJO_MANANA = {**PREVISION, "clave": "SENAMHI aviso 522|2026-10-21|emergencia", "dia": "2026-10-21",
               "dia_texto": "miércoles 21", "texto": "SENAMHI prevé lluvias de nivel rojo el miércoles 21"}
ROJO_PASADO = {**PREVISION, "clave": "SENAMHI aviso 522|2026-10-22|emergencia", "dia": "2026-10-22",
               "dia_texto": "jueves 22", "texto": "SENAMHI prevé lluvias de nivel rojo el jueves 22"}
# un aviso que escala: naranja mañana y rojo pasado mañana. La previsión es el rojo (el día más alto, a 41 h) y
# primera_subida el naranja de mañana, el día más cercano que sube el nivel (lo agrega titular._prevision)
ESCALA = {**ROJO_PASADO, "primera_subida": {"dia": "2026-10-21", "nivel": "alerta", "desde": "2026-10-21T05:00:00+00:00"}}

# el latido 'push' de la corrida anterior: con estas reglas (nada que rehacer) y el del código del 03-12-2026,
# sin version, como estaba en producción el 19-12-2026
LATIDO_AL_DIA = {"version": tarea.VERSION_PUSH}
LATIDO_VIEJO = {"temas": [], "zonas": 25, "avisos": [], "fallas": [], "anotados": 0, "enviados": 0, "mensajes": [],
                "proyecto": "appsimpac", "pendientes": [], "credenciales": True}

TITULARES = [_titular("Cajamarca", "alerta"), _titular("Piura", "emergencia"), _titular("Lima", "aviso"),
             _titular("La Libertad", "normal"), _titular("Callao", "sin_dato"), _titular("Madre de Dios", "alerta")]


class _Respuesta(io.BytesIO):
    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False


class _Red:
    """Un urlopen de mentira: responde el token y luego FCM; anota cada pedido y puede fallar por envío."""

    def __init__(self, fallas=None, token=None):
        self.fallas = list(fallas or [])      # excepción (o None) para cada envío a FCM, en orden
        self.token = token or TOKEN_OK
        self.pedidos, self.n = [], 0

    def __call__(self, pedido, timeout=None):
        self.pedidos.append((pedido, timeout))
        if "oauth2" in pedido.full_url or pedido.full_url.endswith("/token"):
            if isinstance(self.token, Exception):
                raise self.token
            return _Respuesta(json.dumps(self.token).encode())
        self.n += 1
        falla = self.fallas.pop(0) if self.fallas else None
        if falla:
            raise falla
        return _Respuesta(json.dumps({"name": f"projects/appsimpac/messages/{self.n}"}).encode())

    def fcm(self):
        return [json.loads(p.data.decode("utf-8"))["message"] for p, _ in self.pedidos if "fcm.googleapis.com" in p.full_url]


def _http_error(codigo, cuerpo=None):
    cuerpo = cuerpo if cuerpo is not None else json.dumps({"error": {"code": codigo, "status": "UNAVAILABLE", "message": "x"}}).encode()
    return urllib.error.HTTPError("https://fcm.googleapis.com/v1/projects/appsimpac/messages:send", codigo, "simulado", {},
                                  io.BytesIO(cuerpo))


# ---------------------------------------------------------------------------------------
# BD simulada
# ---------------------------------------------------------------------------------------
def _columnas(sql):
    campos = re.search(r"select\s+(.*?)\s+from\s", sql, re.S | re.I).group(1)
    return [c.strip().split(" as ")[-1].split(".")[-1] for c in campos.split(",")]


class _Cursor:
    def __init__(self, conn):
        self.conn, self.ultima, self.parametros, self.description = conn, None, None, None

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False

    def execute(self, sql, params=None):
        self.conn.registro.append((sql, params))
        self.conn.eventos.append(sql)
        self.ultima, self.parametros = sql, params
        if sql in _ESCRITURAS:
            self.conn.cambios.append((sql, dict(params)))
        if sql == SQL_LATIDO:
            self.conn.latido_nuevo = json.loads(params[1])
        if sql == tarea.SQL_PREVIO and self.conn.antes_de_releer:
            self.conn.antes_de_releer(self.conn)
        if sql in (tarea.SQL_TITULARES, tarea.SQL_PREVIOS, tarea.SQL_PREVIO):
            self.description = [(c,) for c in _columnas(sql)]

    def fetchone(self):
        if self.ultima == tarea.SQL_TURNO:
            return (self.conn.turno,)
        if self.ultima == tarea.SQL_VERSION:
            # resumen->>'version' (texto, o null si el latido no la trae) y resumen->'rebase_pendiente' (jsonb: dict,
            # o null); ninguna fila si nunca hubo latido
            if self.conn.latido is None:
                return None
            version = self.conn.latido.get("version")
            return (None if version is None else str(version), self.conn.latido.get("rebase_pendiente"))
        assert self.ultima == tarea.SQL_HAY_TABLA, self.ultima
        return (self.conn.migrada,)

    def fetchall(self):
        if self.ultima == tarea.SQL_TITULARES:
            filas = self.conn.titulares
        elif self.ultima == tarea.SQL_PREVIOS:
            filas = list(self.conn.estado.values())
        else:
            filas = [f for f in self.conn.estado.values() if f["zona"] == self.parametros["zona"]]
        return [tuple(f.get(c) for c in _columnas(self.ultima)) for f in filas]


_ESCRITURAS = (tarea.SQL_ENVIADO, tarea.SQL_NIVEL, tarea.SQL_PENDIENTE, tarea.SQL_PREVISION)


class _Conexion:
    """
    BD simulada con transacciones: las escrituras en push_estado quedan en `cambios` hasta commit()
    (rollback() o una excepción dentro de conectar() las descartan), como psycopg sin autocommit.
    `estado` es push_estado confirmado; `eventos` anota cada sentencia, COMMIT y ROLLBACK en orden.
    `latido` es el resumen del latido 'push' confirmado (None: nunca hubo latido); cada corrida lo
    reemplaza al confirmar, como SQL_LATIDO.
    """

    def __init__(self, titulares=TITULARES, previos=(), migrada=True, turno=True, latido=LATIDO_AL_DIA):
        self.migrada, self.turno, self.registro, self.eventos, self.cambios = migrada, turno, [], [], []
        self.titulares = [dict(t) for t in titulares]
        self.estado = {p["zona"]: {**_previo(p["zona"], None), **dict(p)} for p in previos}
        self.latido = dict(latido) if latido is not None else None
        self.latido_nuevo = None
        self.antes_de_releer = None

    def cursor(self):
        return _Cursor(self)

    def params(self, sql):
        return [p for s, p in self.registro if s == sql]

    def commit(self):
        for sql, p in self.cambios:
            fila = self.estado.get(p["zona"])
            if sql == tarea.SQL_ENVIADO:
                fila = fila or _previo(p["zona"], None)
                fila.update(nivel=p["nivel"], titular=p["titular"], mensaje_id=p["mensaje_id"], enviado_en=AHORA,
                            pendiente=None, pendiente_desde=None)
            elif sql == tarea.SQL_NIVEL:
                fila = fila or _previo(p["zona"], None)
                fila.update(nivel=p["nivel"], pendiente=None, pendiente_desde=None)
            elif sql == tarea.SQL_PENDIENTE:
                if fila is None:
                    continue
                fila.update(pendiente=p["pendiente"], pendiente_desde=p["pendiente_desde"])
            elif sql == tarea.SQL_PREVISION:
                fila = fila or _previo(p["zona"], "normal")
                fila.update(prevision=p["prevision"], prevision_en=AHORA)
            self.estado[p["zona"]] = fila
        self.cambios = []
        if self.latido_nuevo is not None:
            self.latido, self.latido_nuevo = self.latido_nuevo, None
        self.eventos.append("COMMIT")

    def rollback(self):
        self.cambios = []
        self.latido_nuevo = None
        self.eventos.append("ROLLBACK")


# ---------------------------------------------------------------------------------------
# Temas y decisión
# ---------------------------------------------------------------------------------------
class TestTemas(unittest.TestCase):
    def test_slug_del_contrato(self):
        casos = {"Cajamarca": "zona_cajamarca", "La Libertad": "zona_la_libertad", "Madre de Dios": "zona_madre_de_dios",
                 "Callao": "zona_callao", "Lima": "zona_lima", "Áncash": "zona_ancash", "San Martín": "zona_san_martin",
                 "Apurímac": "zona_apurimac", "Huánuco": "zona_huanuco", "Junín": "zona_junin"}
        for nombre, esperado in casos.items():
            self.assertEqual(tarea.tema_zona(nombre), esperado, nombre)
        self.assertTrue(all(re.fullmatch(r"[a-z_]+", tarea.tema_zona(n)) for n in casos))

    def test_condicion_une_pais_y_zona(self):
        self.assertEqual(tarea.condicion("La Libertad"), "'pais' in topics || 'zona_la_libertad' in topics")


class TestDecidir(unittest.TestCase):
    def test_sube_a_alerta_o_emergencia(self):
        for previo in (None, "normal", "aviso", "sin_dato"):
            self.assertEqual(tarea.decidir(previo, "alerta"), "alerta", previo)
            self.assertEqual(tarea.decidir(previo, "emergencia"), "alerta", previo)
        self.assertEqual(tarea.decidir("alerta", "emergencia"), "alerta")

    def test_vuelve_la_calma_solo_desde_alerta_o_emergencia(self):
        for previo in ("alerta", "emergencia"):
            self.assertEqual(tarea.decidir(previo, "normal"), "calma", previo)
            # a aviso sigue habiendo avisos: no es calma, es una baja
            self.assertEqual(tarea.decidir(previo, "aviso"), "baja", previo)
        # por debajo de alerta nunca hay mensaje: solo se anota el nivel
        self.assertEqual(tarea.decidir("normal", "aviso"), "nivel")
        self.assertEqual(tarea.decidir("aviso", "normal"), "nivel")
        self.assertEqual(tarea.decidir(None, "aviso"), "nivel")

    def test_nunca_repite_ni_avisa_por_lo_mismo(self):
        for nivel in ("normal", "aviso", "alerta", "emergencia"):
            self.assertIsNone(tarea.decidir(nivel, nivel), nivel)
        self.assertIsNone(tarea.decidir(None, "normal"))        # línea base sin fila: nada que anotar

    def test_fuente_caida_no_es_calma(self):
        for previo in (None, "normal", "aviso", "alerta", "emergencia"):
            self.assertIsNone(tarea.decidir(previo, "sin_dato"), previo)
        self.assertIsNone(tarea.decidir("alerta", "cualquier_cosa"))

    def test_bajar_de_emergencia_a_alerta_se_anota_sin_avisar(self):
        self.assertEqual(tarea.decidir("emergencia", "alerta"), "nivel")

    def test_bajada_con_una_fuente_que_falta_no_hace_nada(self):
        # la alerta de un río caducó porque ANA no responde: eso no es calma ni un nivel nuevo que anotar
        for previo, actual in (("alerta", "normal"), ("alerta", "aviso"), ("emergencia", "alerta"), ("aviso", "normal"),
                               ("emergencia", "aviso")):
            self.assertIsNone(tarea.decidir(previo, actual, confiable=False), (previo, actual))
        # lo que sube se avisa igual: una fuente caída no esconde una alerta que sí llegó
        self.assertEqual(tarea.decidir("normal", "alerta", confiable=False), "alerta")
        self.assertEqual(tarea.decidir("normal", "aviso", confiable=False), "nivel")

    def test_confiable_mira_las_fuentes_que_cuentan_para_el_nivel(self):
        ana = {"fuente": "ana", "afecta_nivel": True, "texto": "x", "corto": "x"}
        lluvia24h = {"fuente": "lluvia24h", "afecta_nivel": False, "texto": "x", "corto": "x"}
        self.assertTrue(tarea.confiable(_titular("Lima", "normal")))
        self.assertTrue(tarea.confiable(_titular("Lima", "normal", faltan=[lluvia24h])))
        self.assertFalse(tarea.confiable(_titular("Lima", "normal", faltan=[ana])))
        self.assertTrue(tarea.confiable({**_titular("Lima", "normal"), "faltan": "[]"}))   # jsonb como texto
        # titular de un worker anterior (sin la lista): no se sabe, no se cree una bajada
        self.assertFalse(tarea.confiable(_titular("Lima", "normal", faltan=None)))

    def test_titular_nuevo_es_el_que_trae_la_lista_de_fuentes(self):
        self.assertTrue(tarea.titular_nuevo(_titular("Lima", "normal")))                  # lista vacía
        self.assertTrue(tarea.titular_nuevo(_titular("Lima", "normal", faltan=[FALTA_ANA])))
        self.assertTrue(tarea.titular_nuevo({**_titular("Lima", "normal"), "faltan": "[]"}))
        self.assertFalse(tarea.titular_nuevo(_titular("Lima", "normal", faltan=None)))     # el del código anterior

    def test_sin_juzgar_es_una_zona_avisada_cuya_bajada_no_se_puede_creer(self):
        alerta, emergencia = _previo("Piura", "alerta"), _previo("Piura", "emergencia")
        for fila in (None, _titular("Piura", "sin_dato"), _titular("Piura", "aviso", faltan=[FALTA_ANA]),
                     _titular("Piura", "normal", faltan=None), _titular("Piura", "otra_cosa")):
            self.assertTrue(tarea.sin_juzgar(alerta, fila), fila)
        self.assertTrue(tarea.sin_juzgar(emergencia, _titular("Piura", "alerta", faltan=[FALTA_ANA])))
        # se puede juzgar: la bajada se cree, o no bajó (aunque falte una fuente)
        for previo, fila in ((alerta, _titular("Piura", "aviso")), (alerta, _titular("Piura", "normal")),
                             (alerta, _titular("Piura", "alerta", faltan=[FALTA_ANA])),
                             (emergencia, _titular("Piura", "emergencia", faltan=None)), (emergencia, _titular("Piura", "alerta"))):
            self.assertFalse(tarea.sin_juzgar(previo, fila), (previo["nivel"], fila))
        # lo avisado por debajo de alerta no tiene bajada que avisar
        for previo in (None, {}, _previo("Piura", "aviso"), _previo("Piura", "normal")):
            self.assertFalse(tarea.sin_juzgar(previo, _titular("Piura", "sin_dato")), previo)


class TestNivelParaAvisar(unittest.TestCase):
    def test_lo_que_sube_por_un_solo_telefono_espera(self):
        for nivel, confirmado, avisado, esperado in (
                ("alerta", None, None, "alerta"),               # nada depende de un solo teléfono
                ("alerta", "normal", None, "normal"),
                ("alerta", "aviso", "normal", "aviso"),
                ("alerta", "normal", "aviso", "aviso"),         # la espera no baja lo que ya se avisó
                ("emergencia", "alerta", "aviso", "alerta"),    # la parte confirmada sí se avisa
                ("emergencia", "normal", "alerta", "alerta"),
                ("alerta", "normal", "alerta", "alerta"),       # no sube: nada cambia
                ("alerta", "normal", "emergencia", "alerta"),
                ("sin_dato", "normal", "alerta", "sin_dato")):
            with self.subTest(nivel=nivel, confirmado=confirmado, avisado=avisado):
                previo = _previo("Piura", avisado) if avisado else None
                self.assertEqual(tarea.nivel_para_avisar({"nivel": nivel, "nivel_confirmado": confirmado}, previo), esperado)


class TestPrevisionCercana(unittest.TestCase):
    """La previsión que retiene una bajada: alerta o emergencia para un día que empieza dentro de RETENER_H horas."""

    def test_dia_que_empieza_dentro_de_24_horas(self):
        fila = _titular("La Libertad", "aviso", prevision=NARANJA_MANANA)
        self.assertEqual(tarea.prevision_cercana(fila, AHORA), NARANJA_MANANA)
        # el límite: el miércoles 21 a las 00:00 de Lima (05:00 UTC) menos 24 h
        self.assertIsNotNone(tarea.prevision_cercana(fila, datetime(2026, 10, 20, 5, 0, tzinfo=timezone.utc)))
        self.assertIsNone(tarea.prevision_cercana(fila, datetime(2026, 10, 20, 4, 59, tzinfo=timezone.utc)))
        self.assertEqual(tarea.RETENER_H, 24)

    def test_dia_que_ya_empezo_tambien(self):
        # el titular se revisó a las 23:50 y el push corre a las 00:05: el día de la previsión ya empezó
        fila = _titular("La Libertad", "aviso", prevision=NARANJA_MANANA)
        self.assertIsNotNone(tarea.prevision_cercana(fila, datetime(2026, 10, 21, 5, 5, tzinfo=timezone.utc)))

    def test_dia_lejano_amarillo_o_sin_prevision_no(self):
        self.assertIsNone(tarea.prevision_cercana(_titular("La Libertad", "aviso", prevision=NARANJA_PASADO), AHORA))
        amarillo = {**NARANJA_MANANA, "clave": "SENAMHI aviso 522|2026-10-21|aviso", "nivel": "aviso", "color": "amarillo"}
        self.assertIsNone(tarea.prevision_cercana(_titular("La Libertad", "normal", prevision=amarillo), AHORA))
        self.assertIsNone(tarea.prevision_cercana(_titular("La Libertad", "aviso"), AHORA))

    def test_dia_ilegible_no_retiene_y_jsonb_como_texto_si(self):
        for dia in (None, "", "mañana", "2026-13-40"):
            fila = _titular("La Libertad", "aviso", prevision={**NARANJA_MANANA, "dia": dia})
            self.assertIsNone(tarea.prevision_cercana(fila, AHORA), dia)
        self.assertIsNotNone(tarea.prevision_cercana({"prevision": json.dumps(NARANJA_MANANA)}, AHORA))

    def test_con_un_aviso_que_escala_retiene_el_dia_mas_cercano_que_sube(self):
        # naranja mañana y rojo pasado mañana: la previsión es el rojo, a 41 h; sin primera_subida no retiene nada
        self.assertIsNone(tarea.prevision_cercana(_titular("La Libertad", "aviso", prevision=ROJO_PASADO), AHORA))
        fila = _titular("La Libertad", "aviso", prevision=ESCALA)
        self.assertEqual(tarea.prevision_cercana(fila, AHORA), ESCALA["primera_subida"])
        # el mismo límite: 24 h antes de las 00:00 de Lima del miércoles 21
        self.assertIsNotNone(tarea.prevision_cercana(fila, datetime(2026, 10, 20, 5, 0, tzinfo=timezone.utc)))
        self.assertIsNone(tarea.prevision_cercana(fila, datetime(2026, 10, 20, 4, 59, tzinfo=timezone.utc)))
        self.assertIsNotNone(tarea.prevision_cercana({"prevision": json.dumps(ESCALA)}, AHORA))

    def test_primera_subida_ilegible_lejana_o_amarilla_no_retiene(self):
        for subida in (None, "mañana", [], {"dia": "x", "nivel": "alerta"}, {"dia": None, "nivel": "emergencia"},
                       {"dia": "2026-10-21", "nivel": "aviso"}, {"dia": "2026-10-22", "nivel": "alerta"},
                       {"dia": "2026-10-21"}):
            fila = _titular("La Libertad", "aviso", prevision={**ROJO_PASADO, "primera_subida": subida})
            self.assertIsNone(tarea.prevision_cercana(fila, AHORA), subida)
        # la previsión cercana retiene igual, traiga lo que traiga primera_subida
        cercana = {**NARANJA_MANANA, "primera_subida": "x"}
        self.assertEqual(tarea.prevision_cercana(_titular("La Libertad", "aviso", prevision=cercana), AHORA), cercana)

    def test_con_minimo_emergencia_solo_retiene_el_rojo(self):
        def cercana(prevision):
            return tarea.prevision_cercana(_titular("Lambayeque", "alerta", prevision=prevision), AHORA, minimo="emergencia")
        self.assertEqual(cercana(ROJO_MANANA), ROJO_MANANA)
        self.assertIsNone(cercana(NARANJA_MANANA))
        self.assertIsNone(cercana(ROJO_PASADO))
        # el naranja de mañana no trae de vuelta una emergencia, y el rojo de pasado mañana está lejos
        self.assertIsNone(cercana(ESCALA))
        self.assertEqual(cercana({**ROJO_PASADO, "primera_subida": {"dia": "2026-10-21", "nivel": "emergencia"}}),
                         {"dia": "2026-10-21", "nivel": "emergencia"})


# ---------------------------------------------------------------------------------------
# Mensaje
# ---------------------------------------------------------------------------------------
class TestMensaje(unittest.TestCase):
    def test_alerta_segun_el_contrato(self):
        m = tarea.armar_mensaje("Cajamarca", "alerta", "Cajamarca: 2 avisos de SENAMHI.", GENERADO, "alerta")
        self.assertEqual(m["notification"], {"title": "SIFEC: ALERTA en Cajamarca", "body": "Cajamarca: 2 avisos de SENAMHI."})
        self.assertEqual(m["data"], {"nivel": "alerta", "zona": "Cajamarca", "generado_en": "2026-10-20T11:30:00+00:00",
                                     "ruta": "/alertas", "tipo": "alerta"})
        self.assertTrue(all(isinstance(v, str) for v in m["data"].values()))   # FCM exige texto en data
        # el tema de la zona como collapse_key y etiqueta: el mensaje nuevo de la zona reemplaza al anterior
        self.assertEqual(m["android"], {"priority": "high", "collapse_key": "zona_cajamarca",
                                        "notification": {"tag": "zona_cajamarca"}})
        self.assertNotIn("topic", m)
        self.assertNotIn("condition", m)

    def test_emergencia_y_calma(self):
        m = tarea.armar_mensaje("Madre de Dios", "emergencia", "x", GENERADO, "alerta")
        self.assertEqual(m["notification"]["title"], "SIFEC: EMERGENCIA en Madre de Dios")
        c = tarea.armar_mensaje("Piura", "normal", "Piura: sin avisos de SENAMHI.", GENERADO, "calma")
        self.assertEqual(c["notification"]["title"], "SIFEC: vuelve la calma en Piura")
        self.assertEqual((c["data"]["nivel"], c["android"]["priority"]), ("normal", "normal"))

    def test_baja_a_aviso(self):
        corto = "La Libertad: aviso amarillo de SENAMHI por lluvias; SENAMHI prevé lluvias de nivel naranja el jueves 22."
        m = tarea.armar_mensaje("La Libertad", "aviso", corto, GENERADO, "baja")
        self.assertEqual(m["notification"], {"title": "SIFEC: La Libertad baja a AVISO", "body": corto})
        self.assertEqual(m["data"], {"nivel": "aviso", "zona": "La Libertad", "generado_en": "2026-10-20T11:30:00+00:00",
                                     "ruta": "/alertas", "tipo": "baja"})
        # como la calma: reemplaza a la alerta de la zona en la bandeja y no despierta al teléfono
        self.assertEqual(m["android"], {"priority": "normal", "collapse_key": "zona_la_libertad",
                                        "notification": {"tag": "zona_la_libertad"}})

    def test_cuerpo_prefiere_el_corto(self):
        self.assertEqual(tarea.cuerpo_mensaje(_titular("Lima", "alerta", corto="corto", titular="largo")), "corto")
        self.assertEqual(tarea.cuerpo_mensaje(_titular("Lima", "alerta", corto="", titular="largo")), "largo")
        self.assertIn("Lima", tarea.cuerpo_mensaje({"departamento": "Lima", "titular_corto": None, "titular": None}))

    def test_cuerpo_dice_si_los_caudales_llegan_por_telefonos(self):
        # el titular lo anota en insumos.horas.caudal_telefonos (jsonb: True, o su texto)
        for telefonos in (True, "true"):
            with self.subTest(telefonos=telefonos):
                fila = {**_titular("Piura", "alerta", corto="Piura: río Chira en alerta."), "telefonos": telefonos}
                self.assertEqual(tarea.cuerpo_mensaje(fila), "Piura: río Chira en alerta. Los caudales de ANA llegan "
                                                             "desde teléfonos con la app SIFEC.")
        for telefonos in (None, False, "false", "sí", 1):
            with self.subTest(telefonos=telefonos):
                fila = {**_titular("Piura", "alerta", corto="Piura: río Chira en alerta."), "telefonos": telefonos}
                self.assertEqual(tarea.cuerpo_mensaje(fila), "Piura: río Chira en alerta.")

    def test_prevision(self):
        m = tarea.mensaje_prevision("Cajamarca", PREVISION, GENERADO)
        self.assertEqual(m["notification"]["title"], "SIFEC: SENAMHI prevé lluvias de nivel rojo en Cajamarca el domingo 25")
        self.assertEqual(m["notification"]["body"], "SENAMHI prevé lluvias de nivel rojo el domingo 25. "
                                                    "Lluvias de fuerte intensidad en la sierra norte, del 23 al 25 oct")
        self.assertEqual((m["data"]["nivel"], m["data"]["tipo"]), ("emergencia", "prevision"))
        # no es para actuar ya, y no reemplaza en la bandeja una alerta de ahora de la misma zona
        self.assertEqual(m["android"], {"priority": "normal", "collapse_key": "zona_cajamarca_prevision",
                                        "notification": {"tag": "zona_cajamarca_prevision"}})

    def test_generado_en_sin_zona_horaria_se_toma_como_utc(self):
        m = tarea.armar_mensaje("Lima", "alerta", "x", datetime(2026, 10, 20, 11, 30), "alerta")
        self.assertEqual(m["data"]["generado_en"], "2026-10-20T11:30:00+00:00")


# ---------------------------------------------------------------------------------------
# Credenciales y token
# ---------------------------------------------------------------------------------------
class TestCredenciales(unittest.TestCase):
    def test_vacio_es_none(self):
        self.assertIsNone(tarea.cargar_credenciales(""))
        self.assertIsNone(tarea.cargar_credenciales(None))
        self.assertIsNone(tarea.cargar_credenciales("   "))

    def test_json_directo_y_base64(self):
        texto = json.dumps(INFO)
        self.assertEqual(tarea.cargar_credenciales(texto)["project_id"], "appsimpac")
        b64 = base64.b64encode(texto.encode()).decode()
        self.assertEqual(tarea.cargar_credenciales(b64)["client_email"], INFO["client_email"])

    def test_ruta_a_archivo(self):
        import tempfile, os
        with tempfile.TemporaryDirectory() as d:
            ruta = os.path.join(d, "cuenta.json")
            with open(ruta, "w", encoding="utf-8") as f:
                json.dump(INFO, f)
            self.assertEqual(tarea.cargar_credenciales(ruta)["project_id"], "appsimpac")

    def test_invalidas_sin_repetir_el_valor(self):
        for valor in ("no-es-nada", "e30=", json.dumps({"project_id": "x"}), "[1]", "/ruta/que/no/existe.json"):
            with self.assertRaises(tarea.CredencialesInvalidas) as ctx:
                tarea.cargar_credenciales(valor)
            self.assertNotIn(valor, str(ctx.exception))


class TestToken(unittest.TestCase):
    def test_pide_el_token_con_el_jwt_firmado(self):
        red = _Red()
        with mock.patch.object(tarea, "_firmar", lambda info, carga: f"JWT({carga['iss']},{carga['scope']},{carga['aud']})"):
            token, vence = tarea.obtener_token(INFO, red, ahora_s=1_000_000)
        self.assertEqual((token, vence), ("ya29.simulado", 1_000_000 + 3599))
        [(pedido, timeout)] = red.pedidos
        self.assertEqual((pedido.full_url, pedido.get_method(), timeout), (INFO["token_uri"], "POST", tarea.TIMEOUT_S))
        cuerpo = dict(urllib.parse.parse_qsl(pedido.data.decode()))
        self.assertEqual(cuerpo["grant_type"], "urn:ietf:params:oauth:grant-type:jwt-bearer")
        self.assertEqual(cuerpo["assertion"], f"JWT({INFO['client_email']},{tarea.ALCANCE},{INFO['token_uri']})")

    def test_carga_del_jwt(self):
        cargas = []
        with mock.patch.object(tarea, "_firmar", lambda info, carga: cargas.append(carga) or "x"):
            tarea.obtener_token(INFO, _Red(), ahora_s=1_000_000.7)
        [carga] = cargas
        self.assertEqual(carga, {"iss": INFO["client_email"], "scope": tarea.ALCANCE, "aud": INFO["token_uri"],
                                 "iat": 1_000_000, "exp": 1_003_600})

    def test_sin_access_token_son_credenciales_invalidas(self):
        with mock.patch.object(tarea, "_firmar", lambda info, carga: "x"):
            with self.assertRaises(tarea.CredencialesInvalidas):
                tarea.obtener_token(INFO, _Red(token={"error": "invalid_grant"}))

    def test_cache_reutiliza_el_token_vigente(self):
        tarea._token_cache.update(token=None, vence=0.0, correo=None)
        red = _Red()
        with mock.patch.object(tarea, "_firmar", lambda info, carga: "x"):
            t1 = tarea.token_vigente(INFO, red)
            t2 = tarea.token_vigente(INFO, red)
        self.assertEqual((t1, t2), ("ya29.simulado", "ya29.simulado"))
        self.assertEqual(len(red.pedidos), 1)
        tarea._token_cache.update(token=None, vence=0.0, correo=None)

    def test_sin_google_auth_el_error_es_claro(self):
        import builtins
        real = builtins.__import__

        def sin_google(nombre, *a, **k):
            if nombre.startswith("google"):
                raise ImportError("No module named 'google'")
            return real(nombre, *a, **k)

        with mock.patch.object(builtins, "__import__", sin_google):
            with self.assertRaises(RuntimeError) as ctx:
                tarea._firmar(INFO, {})
        self.assertIn("google-auth", str(ctx.exception))


# ---------------------------------------------------------------------------------------
# Envío y errores HTTP
# ---------------------------------------------------------------------------------------
class TestEnviar(unittest.TestCase):
    def test_envio_correcto(self):
        red = _Red()
        mensaje = {**tarea.armar_mensaje("Cajamarca", "alerta", "x", GENERADO, "alerta"), "condition": tarea.condicion("Cajamarca")}
        mid = tarea.enviar(mensaje, "appsimpac", "ya29.simulado", red)
        self.assertEqual(mid, "projects/appsimpac/messages/1")
        [(pedido, timeout)] = red.pedidos
        self.assertEqual(pedido.full_url, "https://fcm.googleapis.com/v1/projects/appsimpac/messages:send")
        self.assertEqual(pedido.get_header("Authorization"), "Bearer ya29.simulado")
        self.assertEqual(json.loads(pedido.data.decode("utf-8")), {"message": mensaje})
        self.assertEqual(timeout, tarea.TIMEOUT_S)

    def test_401_y_403_son_credenciales(self):
        for codigo in (401, 403):
            with self.assertRaises(tarea.CredencialesInvalidas) as ctx:
                tarea.enviar({}, "appsimpac", "t", _Red(fallas=[_http_error(codigo)]))
            self.assertIn(f"HTTP {codigo}", str(ctx.exception))
            self.assertNotIn("Bearer", str(ctx.exception))

    def test_otros_errores_son_falla_de_envio(self):
        for falla in (_http_error(500), _http_error(429), _http_error(400, b"no json"), urllib.error.URLError("caído"),
                      TimeoutError("timed out")):
            with self.assertRaises(tarea.FallaEnvio):
                tarea.enviar({}, "appsimpac", "t", _Red(fallas=[falla]))

    def test_detalle_http_trae_el_status_de_google(self):
        e = _http_error(404, json.dumps({"error": {"status": "NOT_FOUND", "message": "Requested entity was not found."}}).encode())
        self.assertEqual(tarea._detalle_http(e), "HTTP 404 NOT_FOUND")


# ---------------------------------------------------------------------------------------
# La tarea completa con la BD simulada
# ---------------------------------------------------------------------------------------
class TestTarea(unittest.TestCase):
    def setUp(self):
        logging.disable(logging.ERROR)
        self.addCleanup(logging.disable, logging.NOTSET)
        tarea._token_cache.update(token=None, vence=0.0, correo=None)
        self.addCleanup(tarea._token_cache.update, token=None, vence=0.0, correo=None)

    def correr(self, conn=None, credenciales="", red=None, proyecto="", ahora=AHORA):
        conn = conn or _Conexion()
        devuelto = self.correr_sin_latido(conn, credenciales, red, proyecto, ahora)
        [(servicio, datos)] = conn.params(SQL_LATIDO)       # el latido se escribe siempre, y una sola vez
        self.assertEqual(servicio, "push")
        resumen = json.loads(datos)
        self.assertEqual(resumen, devuelto)
        return conn, resumen

    def correr_sin_latido(self, conn, credenciales="", red=None, proyecto="", ahora=AHORA):
        """Una corrida; conectar() hace como psycopg: commit al salir, rollback si hay una excepción."""
        conn.registro.clear()
        self.red = red or _Red()

        @contextmanager
        def falso_conectar():
            try:
                yield conn
            except BaseException:
                conn.rollback()
                raise
            conn.commit()

        ajustes = types.SimpleNamespace(credenciales=credenciales, proyecto=proyecto)
        with mock.patch.object(tarea, "conectar", falso_conectar), mock.patch.object(tarea, "ajustes_push", lambda: ajustes), \
                mock.patch.object(tarea, "_firmar", lambda info, carga: "jwt-simulado"):
            return tarea.actualizar(ahora, abrir=self.red)

    def test_sin_credenciales_no_envia_nada_ni_toca_el_estado(self):
        conn, resumen = self.correr()
        self.assertEqual(self.red.pedidos, [])
        self.assertEqual(conn.params(tarea.SQL_ENVIADO) + conn.params(tarea.SQL_NIVEL), [])
        self.assertEqual(resumen["fallas"], [])
        self.assertIn(tarea.AVISO_SIN_CREDENCIALES, resumen["avisos"])
        self.assertEqual((resumen["zonas"], resumen["enviados"], resumen["credenciales"], resumen["proyecto"]),
                         (6, 0, False, None))
        # lo que habría mandado queda a la vista: las dos alertas y la emergencia, nunca el aviso de Lima
        self.assertEqual(resumen["pendientes"], [{"zona": "Cajamarca", "nivel": "alerta", "tipo": "alerta"},
                                                 {"zona": "Piura", "nivel": "emergencia", "tipo": "alerta"},
                                                 {"zona": "Madre de Dios", "nivel": "alerta", "tipo": "alerta"}])

    def test_credenciales_ilegibles_tampoco_envian(self):
        conn, resumen = self.correr(credenciales="esto-no-es-base64-ni-json")
        self.assertEqual(self.red.pedidos, [])
        self.assertEqual(resumen["fallas"], ["credenciales"])
        self.assertTrue(resumen["avisos"][0].startswith("FIREBASE_CREDENCIALES ilegible"))
        self.assertNotIn("esto-no-es-base64", json.dumps(resumen))

    def test_sin_migracion_solo_latido(self):
        conn, resumen = self.correr(_Conexion(migrada=False), credenciales=json.dumps(INFO))
        self.assertEqual(resumen["fallas"], ["migracion"])
        self.assertEqual(self.red.pedidos, [])
        self.assertEqual([s for s, _ in conn.registro], [tarea.SQL_HAY_TABLA, SQL_LATIDO])

    def test_primera_corrida_avisa_las_alertas_vigentes_una_vez(self):
        conn, resumen = self.correr(credenciales=json.dumps(INFO))
        enviados = self.red.fcm()
        self.assertEqual([m["notification"]["title"] for m in enviados],
                         ["SIFEC: ALERTA en Cajamarca", "SIFEC: EMERGENCIA en Piura", "SIFEC: ALERTA en Madre de Dios"])
        self.assertEqual(enviados[0]["notification"]["body"], TITULARES[0]["titular_corto"])
        self.assertEqual(enviados[0]["condition"], "'pais' in topics || 'zona_cajamarca' in topics")
        self.assertEqual(enviados[0]["data"], {"nivel": "alerta", "zona": "Cajamarca", "generado_en": "2026-10-20T11:30:00+00:00",
                                               "ruta": "/alertas", "tipo": "alerta"})
        self.assertEqual(enviados[2]["android"]["notification"]["tag"], "zona_madre_de_dios")
        self.assertNotIn("topic", enviados[0])
        # un solo token para los tres envíos
        self.assertEqual(len(self.red.pedidos), 4)
        # el estado: las tres enviadas con su id, y Lima (aviso) anotada sin mensaje; nada para normal ni sin_dato
        escritos = conn.params(tarea.SQL_ENVIADO)
        self.assertEqual([(e["zona"], e["nivel"], e["mensaje_id"]) for e in escritos],
                         [("Cajamarca", "alerta", "projects/appsimpac/messages/1"), ("Piura", "emergencia", "projects/appsimpac/messages/2"),
                          ("Madre de Dios", "alerta", "projects/appsimpac/messages/3")])
        self.assertEqual(escritos[0]["titular"], TITULARES[0]["titular_corto"])
        self.assertEqual(conn.params(tarea.SQL_NIVEL), [{"zona": "Lima", "nivel": "aviso"}])
        self.assertEqual({k: resumen[k] for k in ("zonas", "enviados", "temas", "anotados", "pendientes", "proyecto", "credenciales", "fallas")},
                         {"zonas": 6, "enviados": 3, "temas": ["zona_cajamarca", "zona_piura", "zona_madre_de_dios"], "anotados": 1,
                          "pendientes": [], "proyecto": "appsimpac", "credenciales": True, "fallas": []})
        self.assertEqual(resumen["mensajes"][0], {"zona": "Cajamarca", "nivel": "alerta", "tema": "zona_cajamarca", "tipo": "alerta",
                                                  "mensaje_id": "projects/appsimpac/messages/1"})
        # todo dentro del candado y el latido al final, en la misma conexión
        sentencias = [s for s, _ in conn.registro]
        self.assertLess(sentencias.index(tarea.SQL_CANDADO), sentencias.index(tarea.SQL_TITULARES))
        self.assertEqual(sentencias[-1], SQL_LATIDO)
        # ni la clave ni el token aparecen en el latido
        texto = json.dumps(resumen)
        self.assertNotIn("SIMULADA", texto)
        self.assertNotIn("ya29", texto)

    def test_segunda_corrida_igual_no_repite_nada(self):
        previos = [_previo("Cajamarca", "alerta"), _previo("Piura", "emergencia"), _previo("Madre de Dios", "alerta"),
                   _previo("Lima", "aviso")]
        conn, resumen = self.correr(_Conexion(previos=previos), credenciales=json.dumps(INFO))
        self.assertEqual(self.red.pedidos, [])
        self.assertEqual(conn.params(tarea.SQL_ENVIADO) + conn.params(tarea.SQL_NIVEL), [])
        self.assertEqual((resumen["enviados"], resumen["anotados"], resumen["pendientes"], resumen["fallas"]), (0, 0, [], []))

    def test_el_texto_del_titular_cambia_pero_el_nivel_no(self):
        previos = [_previo("Cajamarca", "alerta", titular="otro texto de antes")]
        conn, resumen = self.correr(_Conexion(titulares=[_titular("Cajamarca", "alerta")], previos=previos), credenciales=json.dumps(INFO))
        self.assertEqual(self.red.pedidos, [])
        self.assertEqual(resumen["enviados"], 0)

    def test_vuelve_la_calma_y_de_alerta_a_emergencia(self):
        titulares = [_titular("Cajamarca", "normal", corto="Cajamarca: sin avisos de SENAMHI; 3 ríos de ANA sin pasar su nivel."),
                     _titular("Piura", "emergencia"), _titular("Lima", "aviso"), _titular("Tumbes", "alerta")]
        # la bajada de Cajamarca y Lima ya se vio en la revisión anterior del titular (30 min antes): está confirmada
        antes = GENERADO - timedelta(minutes=30)
        previos = [_previo("Cajamarca", "alerta", pendiente="normal", pendiente_desde=antes), _previo("Piura", "alerta"),
                   _previo("Lima", "alerta", pendiente="aviso", pendiente_desde=antes), _previo("Tumbes", "emergencia")]
        conn, resumen = self.correr(_Conexion(titulares=titulares, previos=previos), credenciales=json.dumps(INFO))
        enviados = self.red.fcm()
        # Lima bajó a aviso: sigue con avisos, no es calma
        self.assertEqual([m["notification"]["title"] for m in enviados],
                         ["SIFEC: vuelve la calma en Cajamarca", "SIFEC: EMERGENCIA en Piura", "SIFEC: Lima baja a AVISO"])
        self.assertEqual(enviados[0]["notification"]["body"], titulares[0]["titular_corto"])
        self.assertEqual(enviados[2]["notification"]["body"], titulares[2]["titular_corto"])
        self.assertEqual((enviados[0]["data"]["nivel"], enviados[0]["data"]["tipo"]), ("normal", "calma"))
        self.assertEqual((enviados[2]["data"]["nivel"], enviados[2]["data"]["tipo"]), ("aviso", "baja"))
        self.assertEqual([m["android"]["collapse_key"] for m in enviados], ["zona_cajamarca", "zona_piura", "zona_lima"])
        # Tumbes bajó de emergencia a alerta: se anota, no se avisa
        self.assertEqual(conn.params(tarea.SQL_NIVEL), [{"zona": "Tumbes", "nivel": "alerta"}])
        self.assertEqual([m["tipo"] for m in resumen["mensajes"]], ["calma", "alerta", "baja"])
        self.assertEqual((conn.estado["Cajamarca"]["nivel"], conn.estado["Cajamarca"]["pendiente"]), ("normal", None))
        self.assertEqual((conn.estado["Lima"]["nivel"], conn.estado["Lima"]["pendiente"]), ("aviso", None))

    def test_fuente_caida_no_borra_ni_avisa(self):
        conn, resumen = self.correr(_Conexion(titulares=[_titular("Cajamarca", "sin_dato")], previos=[_previo("Cajamarca", "alerta")]),
                                    credenciales=json.dumps(INFO))
        self.assertEqual(self.red.pedidos, [])
        self.assertEqual(conn.params(tarea.SQL_ENVIADO) + conn.params(tarea.SQL_NIVEL), [])

    def test_fcm_rechaza_las_credenciales_y_se_detiene(self):
        red = _Red(fallas=[_http_error(401, json.dumps({"error": {"status": "UNAUTHENTICATED"}}).encode())])
        conn, resumen = self.correr(credenciales=json.dumps(INFO), red=red)
        self.assertEqual(len(red.fcm()), 1)                  # no insistió con Piura ni Madre de Dios
        self.assertEqual(resumen["fallas"], ["credenciales"])
        self.assertIn("Cajamarca: FCM rechazó las credenciales (HTTP 401 UNAUTHENTICATED)", resumen["avisos"])
        self.assertEqual(conn.params(tarea.SQL_ENVIADO), [])
        self.assertEqual([p["zona"] for p in resumen["pendientes"]], ["Cajamarca", "Piura", "Madre de Dios"])
        self.assertEqual(conn.params(tarea.SQL_NIVEL), [{"zona": "Lima", "nivel": "aviso"}])   # lo anotado no depende de FCM

    def test_falla_de_fcm_en_una_zona_sigue_con_las_otras_y_no_anota_la_fallida(self):
        red = _Red(fallas=[_http_error(503)])
        conn, resumen = self.correr(credenciales=json.dumps(INFO), red=red)
        self.assertEqual(len(red.fcm()), 3)
        self.assertEqual([e["zona"] for e in conn.params(tarea.SQL_ENVIADO)], ["Piura", "Madre de Dios"])
        self.assertEqual(resumen["fallas"], ["envio"])
        self.assertEqual(resumen["pendientes"], [{"zona": "Cajamarca", "nivel": "alerta", "tipo": "alerta"}])
        self.assertEqual((resumen["enviados"], resumen["temas"]), (2, ["zona_piura", "zona_madre_de_dios"]))
        self.assertIn("Cajamarca: HTTP 503 UNAVAILABLE", resumen["avisos"])

    def test_tras_tres_fallas_seguidas_no_insiste(self):
        titulares = [_titular(z, "alerta") for z in ("Cajamarca", "Piura", "Lima", "Tumbes", "Ica")]
        red = _Red(fallas=[urllib.error.URLError("caído")] * 5)
        conn, resumen = self.correr(_Conexion(titulares=titulares), credenciales=json.dumps(INFO), red=red)
        self.assertEqual(len(red.fcm()), tarea.MAX_FALLAS_SEGUIDAS)
        self.assertEqual(len(resumen["pendientes"]), 5)
        self.assertTrue(any("3 veces seguidas" in a for a in resumen["avisos"]))

    def test_no_se_obtiene_el_token(self):
        red = _Red(token=urllib.error.URLError("sin red"))
        conn, resumen = self.correr(credenciales=json.dumps(INFO), red=red)
        self.assertEqual(red.fcm(), [])
        self.assertEqual(resumen["fallas"], ["token"])
        self.assertEqual(conn.params(tarea.SQL_ENVIADO), [])
        self.assertEqual(len(resumen["pendientes"]), 3)

    def test_token_rechazado_son_credenciales(self):
        red = _Red(token={"error": "invalid_grant", "error_description": "Invalid JWT Signature."})
        conn, resumen = self.correr(credenciales=json.dumps(INFO), red=red)
        self.assertEqual(resumen["fallas"], ["credenciales"])
        self.assertEqual(red.fcm(), [])

    def test_pasado_el_plazo_deja_el_resto_para_la_proxima(self):
        with mock.patch.object(tarea, "PLAZO_S", -1):
            conn, resumen = self.correr(credenciales=json.dumps(INFO))
        self.assertEqual(self.red.pedidos, [])
        self.assertEqual(len(resumen["pendientes"]), 3)
        self.assertTrue(any("plazo" in a for a in resumen["avisos"]))
        self.assertEqual(resumen["fallas"], [])

    def test_proyecto_de_la_variable_manda_sobre_el_json(self):
        conn, resumen = self.correr(credenciales=json.dumps(INFO), proyecto="otro-proyecto")
        self.assertEqual(resumen["proyecto"], "otro-proyecto")
        self.assertTrue(all("/projects/otro-proyecto/" in p.full_url for p, _ in self.red.pedidos if "fcm." in p.full_url))

    def test_titulares_vacios(self):
        conn, resumen = self.correr(_Conexion(titulares=[]), credenciales=json.dumps(INFO))
        self.assertEqual((resumen["zonas"], resumen["enviados"], self.red.pedidos), (0, 0, []))
        self.assertIn(tarea.AVISO_SIN_TITULARES, resumen["avisos"])

    def test_solo_titulares_revisados_hace_poco(self):
        # si la tarea titular se detiene, el avisador no decide con un nivel viejo
        self.assertIn("where revisado_en > now() - interval '90 minutes'", tarea.SQL_TITULARES)
        for columna in ("revisado_en", "insumos->'faltan' as faltan", "insumos->'prevision' as prevision",
                        "insumos->'horas'->'caudal_telefonos' as telefonos",
                        "insumos->>'nivel_confirmado' as nivel_confirmado"):
            self.assertIn(columna, tarea.SQL_TITULARES)

    def test_lo_que_dice_un_solo_telefono_no_se_envia_hasta_que_se_confirma(self):
        # Piura en emergencia por un río que dice un solo teléfono y Tumbes en alerta confirmada: sale solo Tumbes.
        # Cuando el titular ya no trae nivel_confirmado (otro teléfono mandó lo mismo), sale Piura
        titulares = [{**_titular("Piura", "emergencia"), "nivel_confirmado": "normal"}, _titular("Tumbes", "alerta")]
        conn = _Conexion(titulares=titulares, previos=[_previo("Piura", "normal")])
        _, r1 = self.correr(conn)   # sin credenciales también se ve en el latido
        self.assertEqual((r1["en_espera"], [p["zona"] for p in r1["pendientes"]]), (["Piura"], ["Tumbes"]))
        _, r2 = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual([m["notification"]["title"] for m in self.red.fcm()], ["SIFEC: ALERTA en Tumbes"])
        self.assertEqual((r2["en_espera"], conn.estado["Piura"]["nivel"]), (["Piura"], "normal"))
        conn.titulares[0]["nivel_confirmado"] = None
        _, r3 = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual([m["notification"]["title"] for m in self.red.fcm()], ["SIFEC: EMERGENCIA en Piura"])
        self.assertEqual((r3["en_espera"], conn.estado["Piura"]["nivel"]), ([], "emergencia"))

    # --- la calma se confirma con otra revisión del titular ---
    def test_la_calma_espera_otra_revision_del_titular(self):
        conn = _Conexion(titulares=[_titular("Cajamarca", "normal")], previos=[_previo("Cajamarca", "alerta")])
        # 1) primera vez que se ve: se anota como pendiente, no se envía
        _, r1 = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual(self.red.pedidos, [])
        self.assertEqual((conn.estado["Cajamarca"]["nivel"], conn.estado["Cajamarca"]["pendiente"],
                          conn.estado["Cajamarca"]["pendiente_desde"]), ("alerta", "normal", GENERADO))
        self.assertEqual((r1["por_confirmar"], r1["pendientes"], r1["enviados"]), (["Cajamarca"], [], 0))
        # 2) otra corrida del push con el mismo titular (no hubo otra lectura de las fuentes): nada
        _, r2 = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual((self.red.pedidos, r2["por_confirmar"]), ([], ["Cajamarca"]))
        self.assertEqual(conn.params(tarea.SQL_PENDIENTE), [])
        # 3) el titular se revisó otra vez y sigue en normal: ahora sí vuelve la calma
        conn.titulares[0]["revisado_en"] = GENERADO + timedelta(minutes=30)
        _, r3 = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual([m["notification"]["title"] for m in self.red.fcm()], ["SIFEC: vuelve la calma en Cajamarca"])
        self.assertEqual((conn.estado["Cajamarca"]["nivel"], conn.estado["Cajamarca"]["pendiente"]), ("normal", None))
        self.assertEqual(r3["por_confirmar"], [])

    def test_sin_dato_entre_medio_corta_la_confirmacion(self):
        conn = _Conexion(titulares=[_titular("Cajamarca", "normal")], previos=[_previo("Cajamarca", "alerta")])
        self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual(conn.estado["Cajamarca"]["pendiente"], "normal")
        conn.titulares[0].update(nivel="sin_dato", revisado_en=GENERADO + timedelta(minutes=30))
        self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual((conn.estado["Cajamarca"]["nivel"], conn.estado["Cajamarca"]["pendiente"]), ("alerta", None))
        # vuelve a normal: es una primera vez otra vez, no se envía todavía
        conn.titulares[0].update(nivel="normal", revisado_en=GENERADO + timedelta(minutes=60))
        self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual(self.red.pedidos, [])
        self.assertEqual(conn.estado["Cajamarca"]["pendiente_desde"], GENERADO + timedelta(minutes=60))

    def test_bajada_con_una_fuente_caida_no_es_calma(self):
        # pendiente ya visto, pero ahora ANA no responde: ni calma ni nivel nuevo, y el pendiente se borra
        previos = [_previo("Cajamarca", "alerta", pendiente="aviso", pendiente_desde=GENERADO - timedelta(minutes=30))]
        conn = _Conexion(titulares=[_titular("Cajamarca", "aviso", faltan=[FALTA_ANA])], previos=previos)
        _, resumen = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual(self.red.pedidos, [])
        self.assertEqual(conn.params(tarea.SQL_NIVEL), [])
        self.assertEqual((conn.estado["Cajamarca"]["nivel"], conn.estado["Cajamarca"]["pendiente"]), ("alerta", None))
        self.assertEqual(resumen["por_confirmar"], [])

    def test_titular_sin_la_lista_de_fuentes_no_baja(self):
        previos = [_previo("Cajamarca", "alerta", pendiente="normal", pendiente_desde=GENERADO - timedelta(minutes=30))]
        conn = _Conexion(titulares=[_titular("Cajamarca", "normal", faltan=None)], previos=previos)
        self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual(self.red.pedidos, [])
        self.assertEqual(conn.estado["Cajamarca"]["nivel"], "alerta")

    def test_un_aviso_sobre_las_fuentes_que_no_cuenta_no_frena_la_calma(self):
        lluvia24h = {"fuente": "lluvia24h", "afecta_nivel": False, "texto": "x", "corto": "x"}
        previos = [_previo("Cajamarca", "alerta", pendiente="normal", pendiente_desde=GENERADO - timedelta(minutes=30))]
        conn = _Conexion(titulares=[_titular("Cajamarca", "normal", faltan=[lluvia24h])], previos=previos)
        self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual([m["notification"]["title"] for m in self.red.fcm()], ["SIFEC: vuelve la calma en Cajamarca"])

    def test_una_subida_con_una_fuente_caida_se_avisa(self):
        conn = _Conexion(titulares=[_titular("Cajamarca", "alerta", faltan=[FALTA_ANA])])
        self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual([m["notification"]["title"] for m in self.red.fcm()], ["SIFEC: ALERTA en Cajamarca"])

    # --- un commit por mensaje: lo enviado no se repite ---
    def test_lo_enviado_queda_anotado_aunque_la_tarea_muera_a_mitad(self):
        conn = _Conexion()
        # el segundo envío revienta con algo que no es una falla de FCM (p. ej. el límite de tiempo de Celery)
        red = _Red(fallas=[None, RuntimeError("SoftTimeLimitExceeded simulado")])
        with self.assertRaises(RuntimeError):
            self.correr_sin_latido(conn, credenciales=json.dumps(INFO), red=red)
        self.assertEqual((conn.estado["Cajamarca"]["nivel"], conn.estado["Cajamarca"]["mensaje_id"]),
                         ("alerta", "projects/appsimpac/messages/1"))
        self.assertNotIn("Piura", conn.estado)
        self.assertEqual(conn.estado["Lima"]["nivel"], "aviso")        # lo anotado antes de enviar también quedó
        # la corrida siguiente no repite Cajamarca
        _, resumen = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual([m["notification"]["title"] for m in self.red.fcm()],
                         ["SIFEC: EMERGENCIA en Piura", "SIFEC: ALERTA en Madre de Dios"])
        self.assertEqual(resumen["fallas"], [])

    def test_cada_envio_en_su_transaccion_con_el_candado(self):
        conn, _ = self.correr(_Conexion(titulares=[_titular("Cajamarca", "alerta"), _titular("Piura", "emergencia")]),
                              credenciales=json.dumps(INFO))
        eventos = [e for e in conn.eventos if e in (tarea.SQL_CANDADO, tarea.SQL_TURNO, tarea.SQL_PREVIO, tarea.SQL_ENVIADO,
                                                     SQL_LATIDO, "COMMIT")]
        self.assertEqual(eventos, [tarea.SQL_CANDADO, "COMMIT",
                                   tarea.SQL_TURNO, tarea.SQL_PREVIO, tarea.SQL_ENVIADO, "COMMIT",
                                   tarea.SQL_TURNO, tarea.SQL_PREVIO, tarea.SQL_ENVIADO, "COMMIT",
                                   SQL_LATIDO, "COMMIT"])

    def test_otro_worker_ya_lo_envio(self):
        # entre la lectura y el envío, el otro worker avisó la alerta de Cajamarca: al releer, no se repite
        conn = _Conexion(titulares=[_titular("Cajamarca", "alerta")])
        conn.antes_de_releer = lambda c: c.estado.setdefault("Cajamarca", _previo("Cajamarca", "alerta"))
        _, resumen = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual(self.red.fcm(), [])
        self.assertEqual((resumen["enviados"], resumen["omitidos"], resumen["pendientes"]), (0, 1, []))

    def test_si_otro_worker_tiene_el_candado_no_espera(self):
        conn, resumen = self.correr(_Conexion(turno=False), credenciales=json.dumps(INFO))
        self.assertEqual(self.red.fcm(), [])
        self.assertIn(tarea.AVISO_OTRO_WORKER, resumen["avisos"])
        self.assertEqual(len(resumen["pendientes"]), 3)
        self.assertEqual(conn.estado["Lima"]["nivel"], "aviso")

    def test_plazo_deja_lugar_para_el_token_y_un_envio(self):
        self.assertLessEqual(tarea.PLAZO_S, 60 - 2 * tarea.TIMEOUT_S)

    # --- previsión: un día que viene sube el nivel ---
    def test_prevision_se_avisa_una_sola_vez(self):
        conn = _Conexion(titulares=[_titular("Cajamarca", "normal", prevision=PREVISION)])
        _, resumen = self.correr(conn, credenciales=json.dumps(INFO))
        [m] = self.red.fcm()
        self.assertEqual(m["notification"]["title"], "SIFEC: SENAMHI prevé lluvias de nivel rojo en Cajamarca el domingo 25")
        self.assertEqual(m["condition"], "'pais' in topics || 'zona_cajamarca' in topics")
        self.assertEqual(resumen["mensajes"][0]["tipo"], "prevision")
        # se recuerda la clave; la zona sin fila nace con la línea base 'normal' (no se avisó ningún nivel)
        self.assertEqual((conn.estado["Cajamarca"]["prevision"], conn.estado["Cajamarca"]["nivel"]),
                         (PREVISION["clave"], "normal"))
        self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual(self.red.pedidos, [])

    def test_prevision_no_avisa_un_nivel_igual_o_menor(self):
        naranja = {**PREVISION, "clave": "SENAMHI aviso 522|2026-10-25|alerta", "nivel": "alerta", "color": "naranja"}
        amarillo = {**PREVISION, "clave": "SENAMHI aviso 522|2026-10-25|aviso", "nivel": "aviso", "color": "amarillo"}
        titulares = [_titular("Cajamarca", "alerta", prevision=naranja), _titular("Piura", "emergencia", prevision=PREVISION),
                     _titular("Lima", "normal", prevision=amarillo)]
        previos = [_previo("Cajamarca", "alerta"), _previo("Piura", "emergencia")]
        conn, resumen = self.correr(_Conexion(titulares=titulares, previos=previos), credenciales=json.dumps(INFO))
        self.assertEqual(self.red.fcm(), [])

    def test_prevision_mas_baja_del_mismo_aviso_y_dia_no_se_repite(self):
        baja = {**PREVISION, "clave": "SENAMHI aviso 522|2026-10-25|alerta", "nivel": "alerta", "color": "naranja"}
        previos = [_previo("Cajamarca", "normal", prevision=PREVISION["clave"])]
        conn, _ = self.correr(_Conexion(titulares=[_titular("Cajamarca", "normal", prevision=baja)], previos=previos),
                              credenciales=json.dumps(INFO))
        self.assertEqual(self.red.fcm(), [])
        # otro día del mismo aviso sí es otra previsión
        otro_dia = {**baja, "clave": "SENAMHI aviso 522|2026-10-26|alerta", "dia": "2026-10-26", "dia_texto": "lunes 26"}
        conn.titulares[0]["prevision"] = otro_dia
        self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual([m["notification"]["title"] for m in self.red.fcm()],
                         ["SIFEC: SENAMHI prevé lluvias de nivel naranja en Cajamarca el lunes 26"])

    def test_alerta_y_prevision_en_la_misma_corrida(self):
        conn, resumen = self.correr(_Conexion(titulares=[_titular("Cajamarca", "alerta", prevision=PREVISION)]),
                                    credenciales=json.dumps(INFO))
        enviados = self.red.fcm()
        self.assertEqual([m["notification"]["title"] for m in enviados],
                         ["SIFEC: ALERTA en Cajamarca", "SIFEC: SENAMHI prevé lluvias de nivel rojo en Cajamarca el domingo 25"])
        self.assertEqual([m["android"]["collapse_key"] for m in enviados], ["zona_cajamarca", "zona_cajamarca_prevision"])
        self.assertEqual((conn.estado["Cajamarca"]["nivel"], conn.estado["Cajamarca"]["prevision"]),
                         ("alerta", PREVISION["clave"]))

    def test_prevision_sin_credenciales_queda_en_pendientes(self):
        conn, resumen = self.correr(_Conexion(titulares=[_titular("Cajamarca", "normal", prevision=PREVISION)]))
        self.assertEqual(resumen["pendientes"], [{"zona": "Cajamarca", "nivel": "emergencia", "tipo": "prevision"}])
        self.assertEqual(conn.estado, {})

    # --- baja a AVISO: la misma confirmación que la calma ---
    def test_la_baja_a_aviso_espera_otra_revision_y_sale_como_baja(self):
        corto = "La Libertad: aviso amarillo de SENAMHI por lluvias."
        conn = _Conexion(titulares=[_titular("La Libertad", "aviso", corto=corto)], previos=[_previo("La Libertad", "alerta")])
        _, r1 = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual(self.red.pedidos, [])
        self.assertEqual((conn.estado["La Libertad"]["nivel"], conn.estado["La Libertad"]["pendiente"]), ("alerta", "aviso"))
        self.assertEqual(r1["por_confirmar"], ["La Libertad"])
        conn.titulares[0]["revisado_en"] = GENERADO + timedelta(minutes=30)
        _, r2 = self.correr(conn, credenciales=json.dumps(INFO))
        [m] = self.red.fcm()
        self.assertEqual(m["notification"], {"title": "SIFEC: La Libertad baja a AVISO", "body": corto})
        self.assertEqual((m["data"]["tipo"], m["data"]["nivel"], m["android"]["notification"]["tag"]),
                         ("baja", "aviso", "zona_la_libertad"))
        self.assertEqual(r2["mensajes"][0]["tipo"], "baja")
        self.assertEqual((conn.estado["La Libertad"]["nivel"], conn.estado["La Libertad"]["pendiente"]), ("aviso", None))
        self.assertEqual(conn.estado["La Libertad"]["titular"], corto)

    def test_la_baja_vista_y_luego_normal_sale_como_calma(self):
        # se vio en aviso y la revisión siguiente ya está en normal: el mensaje dice lo de ahora
        previos = [_previo("Cajamarca", "alerta", pendiente="aviso", pendiente_desde=GENERADO - timedelta(minutes=30))]
        self.correr(_Conexion(titulares=[_titular("Cajamarca", "normal")], previos=previos), credenciales=json.dumps(INFO))
        self.assertEqual([m["notification"]["title"] for m in self.red.fcm()], ["SIFEC: vuelve la calma en Cajamarca"])

    # --- bajada retenida: mañana vuelve la alerta ---
    def test_bajada_confirmada_se_retiene_si_el_dia_que_viene_vuelve_a_alerta(self):
        antes = GENERADO - timedelta(minutes=30)
        # la previsión del naranja de mañana ya se envió: aquí solo cuenta la retención
        previos = [_previo("La Libertad", "alerta", pendiente="aviso", pendiente_desde=antes, prevision=NARANJA_MANANA["clave"]),
                   _previo("Cajamarca", "emergencia", pendiente="normal", pendiente_desde=antes, prevision=NARANJA_MANANA["clave"])]
        titulares = [_titular("La Libertad", "aviso", prevision=NARANJA_MANANA),
                     _titular("Cajamarca", "normal", prevision=NARANJA_MANANA)]
        conn, resumen = self.correr(_Conexion(titulares=titulares, previos=previos), credenciales=json.dumps(INFO))
        self.assertEqual(self.red.pedidos, [])
        # ni mensaje ni nivel nuevo: el pendiente se queda tal cual
        self.assertEqual(conn.params(tarea.SQL_NIVEL) + conn.params(tarea.SQL_PENDIENTE), [])
        for zona, nivel, pendiente in (("La Libertad", "alerta", "aviso"), ("Cajamarca", "emergencia", "normal")):
            self.assertEqual({k: conn.estado[zona][k] for k in ("nivel", "pendiente", "pendiente_desde")},
                             {"nivel": nivel, "pendiente": pendiente, "pendiente_desde": antes}, zona)
        self.assertEqual((resumen["retenidas"], resumen["por_confirmar"], resumen["pendientes"], resumen["enviados"]),
                         (["La Libertad", "Cajamarca"], [], [], 0))

    def test_la_bajada_vista_por_primera_vez_sigue_esperando_su_confirmacion(self):
        # con previsión cercana o sin ella, la primera vez solo se anota el pendiente
        conn = _Conexion(titulares=[_titular("La Libertad", "aviso", prevision=NARANJA_MANANA)],
                         previos=[_previo("La Libertad", "alerta", prevision=NARANJA_MANANA["clave"])])
        _, resumen = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual(self.red.pedidos, [])
        self.assertEqual((conn.estado["La Libertad"]["pendiente"], conn.estado["La Libertad"]["pendiente_desde"]),
                         ("aviso", GENERADO))
        self.assertEqual((resumen["por_confirmar"], resumen["retenidas"]), (["La Libertad"], []))

    def test_secuencia_de_la_libertad_prevision_y_bajada_retenida(self):
        # 18-12-2026 con las horas de entonces (corrido al 20-10): antes salían la previsión naranja a las 22:47,
        # "vuelve la calma" a las 23:17 y ALERTA a las 00:05; ahora solo la previsión
        def hora(dia, h, m):
            return datetime(2026, 10, dia, h, m, tzinfo=tarea.HORA_PERU)

        conn =_Conexion(titulares=[_titular("La Libertad", "aviso", prevision=NARANJA_MANANA, revisado_en=hora(20, 22, 47))],
                         previos=[_previo("La Libertad", "alerta")])
        self.correr(conn, credenciales=json.dumps(INFO), ahora=hora(20, 22, 47))
        self.assertEqual([m["notification"]["title"] for m in self.red.fcm()],
                         ["SIFEC: SENAMHI prevé lluvias de nivel naranja en La Libertad el miércoles 21"])
        conn.titulares[0]["revisado_en"] = hora(20, 23, 17)
        _, r2 = self.correr(conn, credenciales=json.dumps(INFO), ahora=hora(20, 23, 17))
        self.assertEqual((self.red.pedidos, r2["retenidas"]), ([], ["La Libertad"]))
        # 00:05: el naranja del miércoles ya vale; el titular vuelve a alerta y no trae previsión
        conn.titulares[0].update(nivel="alerta", prevision=None, revisado_en=hora(21, 0, 0))
        _, r3 = self.correr(conn, credenciales=json.dumps(INFO), ahora=hora(21, 0, 5))
        self.assertEqual((self.red.pedidos, r3["retenidas"]), ([], []))
        self.assertEqual((conn.estado["La Libertad"]["nivel"], conn.estado["La Libertad"]["pendiente"]), ("alerta", None))

    def test_si_la_prevision_se_va_la_bajada_sale_en_la_confirmacion_siguiente(self):
        antes = GENERADO - timedelta(minutes=30)
        conn = _Conexion(titulares=[_titular("La Libertad", "aviso", prevision=NARANJA_MANANA)],
                         previos=[_previo("La Libertad", "alerta", pendiente="aviso", pendiente_desde=antes,
                                          prevision=NARANJA_MANANA["clave"])])
        self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual(self.red.pedidos, [])
        # SENAMHI retiró el naranja de mañana: la revisión siguiente ya no trae la previsión
        conn.titulares[0].update(prevision=None, revisado_en=GENERADO + timedelta(minutes=30))
        _, resumen = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual([m["notification"]["title"] for m in self.red.fcm()], ["SIFEC: La Libertad baja a AVISO"])
        self.assertEqual((resumen["retenidas"], conn.estado["La Libertad"]["nivel"]), ([], "aviso"))

    def test_una_prevision_mas_alla_de_24_horas_no_retiene(self):
        previos = [_previo("La Libertad", "alerta", pendiente="aviso", pendiente_desde=GENERADO - timedelta(minutes=30),
                           prevision=NARANJA_PASADO["clave"])]
        conn, resumen = self.correr(_Conexion(titulares=[_titular("La Libertad", "aviso", prevision=NARANJA_PASADO)],
                                              previos=previos), credenciales=json.dumps(INFO))
        self.assertEqual([m["notification"]["title"] for m in self.red.fcm()], ["SIFEC: La Libertad baja a AVISO"])
        self.assertEqual(resumen["retenidas"], [])

    def test_una_bajada_retenida_con_una_fuente_caida_borra_el_pendiente(self):
        # ANA dejó de responder: la bajada no se cree, como siempre (la previsión no cambia eso)
        previos = [_previo("La Libertad", "alerta", pendiente="aviso", pendiente_desde=GENERADO - timedelta(minutes=30),
                           prevision=NARANJA_MANANA["clave"])]
        conn = _Conexion(titulares=[_titular("La Libertad", "aviso", faltan=[FALTA_ANA], prevision=NARANJA_MANANA)],
                         previos=previos)
        _, resumen = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual((conn.estado["La Libertad"]["nivel"], conn.estado["La Libertad"]["pendiente"]), ("alerta", None))
        self.assertEqual((self.red.pedidos, resumen["retenidas"]), ([], []))

    def test_con_un_aviso_que_escala_la_bajada_la_retiene_el_naranja_de_mañana(self):
        # alerta avisada; de noche baja a aviso; mañana naranja y pasado mañana rojo. La previsión es el rojo, a más de
        # 24 h; lo que retiene es primera_subida. Antes: la previsión, "baja a AVISO" a las 23:17 y ALERTA a las 00:05.
        def hora(dia, h, m):
            return datetime(2026, 10, dia, h, m, tzinfo=tarea.HORA_PERU)

        conn = _Conexion(titulares=[_titular("La Libertad", "aviso", prevision=ESCALA, revisado_en=hora(20, 22, 47))],
                         previos=[_previo("La Libertad", "alerta")])
        self.correr(conn, credenciales=json.dumps(INFO), ahora=hora(20, 22, 47))
        self.assertEqual([m["notification"]["title"] for m in self.red.fcm()],
                         ["SIFEC: SENAMHI prevé lluvias de nivel rojo en La Libertad el jueves 22"])
        for h, m in ((23, 17), (23, 47)):
            conn.titulares[0]["revisado_en"] = hora(20, h, m)
            _, r = self.correr(conn, credenciales=json.dumps(INFO), ahora=hora(20, h, m))
            self.assertEqual((self.red.pedidos, r["retenidas"]), ([], ["La Libertad"]), (h, m))
            self.assertEqual((conn.estado["La Libertad"]["nivel"], conn.estado["La Libertad"]["pendiente"]), ("alerta", "aviso"))
        # 00:05 del miércoles: el naranja ya vale; la previsión sigue siendo el rojo del jueves, ya enviada
        conn.titulares[0].update(nivel="alerta", prevision=ROJO_PASADO, revisado_en=hora(21, 0, 0))
        _, r = self.correr(conn, credenciales=json.dumps(INFO), ahora=hora(21, 0, 5))
        self.assertEqual((self.red.pedidos, r["retenidas"]), ([], []))
        self.assertEqual((conn.estado["La Libertad"]["nivel"], conn.estado["La Libertad"]["pendiente"]), ("alerta", None))
        # 00:05 del jueves: llega el rojo, una subida de verdad
        conn.titulares[0].update(nivel="emergencia", prevision=None, revisado_en=hora(22, 0, 0))
        self.correr(conn, credenciales=json.dumps(INFO), ahora=hora(22, 0, 5))
        self.assertEqual([m["notification"]["title"] for m in self.red.fcm()], ["SIFEC: EMERGENCIA en La Libertad"])

    # --- de emergencia a alerta con el rojo de vuelta mañana ---
    def test_de_emergencia_a_alerta_con_el_rojo_de_mañana_el_nivel_avisado_no_baja(self):
        # Lambayeque: emergencia avisada; de noche el titular da alerta y mañana vuelve el rojo. Antes se anotaba
        # alerta y a las 00:05 salía otra vez "EMERGENCIA en Lambayeque".
        conn = _Conexion(titulares=[_titular("Lambayeque", "alerta", prevision=ROJO_MANANA)],
                         previos=[_previo("Lambayeque", "emergencia")])
        _, r1 = self.correr(conn, credenciales=json.dumps(INFO))
        # la previsión del rojo de mañana sale (es un día que viene); el nivel avisado se queda
        self.assertEqual([m["notification"]["title"] for m in self.red.fcm()],
                         ["SIFEC: SENAMHI prevé lluvias de nivel rojo en Lambayeque el miércoles 21"])
        self.assertEqual(conn.params(tarea.SQL_NIVEL), [])
        self.assertEqual((r1["retenidas"], r1["anotados"], conn.estado["Lambayeque"]["nivel"]), (["Lambayeque"], 0, "emergencia"))
        # 00:05 del miércoles 21: el rojo ya vale y no hace falta mensaje
        conn.titulares[0].update(nivel="emergencia", prevision=None, revisado_en=datetime(2026, 10, 21, 5, 0, tzinfo=timezone.utc))
        _, r2 = self.correr(conn, credenciales=json.dumps(INFO), ahora=datetime(2026, 10, 21, 5, 5, tzinfo=timezone.utc))
        self.assertEqual((self.red.pedidos, r2["retenidas"], conn.estado["Lambayeque"]["nivel"]), ([], [], "emergencia"))

    def test_de_emergencia_a_alerta_con_el_rojo_lejano_o_un_naranja_se_anota_como_siempre(self):
        # el rojo de pasado mañana (a 41 h) y el naranja de mañana no traen de vuelta la emergencia dentro de 24 h
        titulares = [_titular("Lambayeque", "alerta", prevision=ROJO_PASADO), _titular("Tumbes", "alerta", prevision=NARANJA_MANANA),
                     _titular("Piura", "alerta", prevision=ESCALA)]
        previos = [_previo(z, "emergencia", prevision=ROJO_PASADO["clave"]) for z in ("Lambayeque", "Piura")] + \
                  [_previo("Tumbes", "emergencia")]
        conn, r = self.correr(_Conexion(titulares=titulares, previos=previos), credenciales=json.dumps(INFO))
        self.assertEqual(self.red.pedidos, [])
        self.assertEqual(conn.params(tarea.SQL_NIVEL), [{"zona": z, "nivel": "alerta"} for z in ("Lambayeque", "Tumbes", "Piura")])
        self.assertEqual((r["retenidas"], r["anotados"]), ([], 3))

    def test_de_emergencia_a_alerta_retenida_borra_una_bajada_vista_antes(self):
        previos = [_previo("Lambayeque", "emergencia", pendiente="aviso", pendiente_desde=GENERADO - timedelta(minutes=30),
                           prevision=ROJO_MANANA["clave"])]
        conn, r = self.correr(_Conexion(titulares=[_titular("Lambayeque", "alerta", prevision=ROJO_MANANA)], previos=previos),
                              credenciales=json.dumps(INFO))
        self.assertEqual(conn.params(tarea.SQL_PENDIENTE), [{"zona": "Lambayeque", "pendiente": None, "pendiente_desde": None}])
        self.assertEqual((conn.estado["Lambayeque"]["nivel"], conn.estado["Lambayeque"]["pendiente"]), ("emergencia", None))
        self.assertEqual((r["retenidas"], self.red.pedidos), (["Lambayeque"], []))

    # --- línea base nueva (VERSION_PUSH) ---
    def test_el_latido_lleva_la_version(self):
        conn, resumen = self.correr(credenciales=json.dumps(INFO))
        self.assertEqual((resumen["version"], resumen["rebase"], resumen["silenciados"], resumen["rebase_pendiente"]),
                         (tarea.VERSION_PUSH, False, [], {}))
        self.assertNotIn("silenciados_por_tipo", resumen)
        self.assertEqual(conn.latido["version"], 2)
        # la version se lee dentro del candado, antes de decidir
        sentencias = [s for s, _ in conn.registro]
        self.assertLess(sentencias.index(tarea.SQL_CANDADO), sentencias.index(tarea.SQL_VERSION))
        self.assertLess(sentencias.index(tarea.SQL_VERSION), sentencias.index(tarea.SQL_TITULARES))
        self.assertEqual(tarea.SQL_VERSION,
                         "select resumen->>'version', resumen->'rebase_pendiente' from latido where servicio = 'push'")

    def test_version_ilegible_cuenta_como_ninguna(self):
        for fila, esperado in ((None, 0), ((None,), 0), (("2",), 2), ((2,), 2), (("x",), 0), (("1",), 1)):
            self.assertEqual(tarea._version(fila), esperado, fila)

    def _al_desplegar(self):
        """push_estado con niveles decididos por el código anterior y los titulares de las reglas nuevas."""
        previos = [_previo("Cajamarca", "emergencia"), _previo("La Libertad", "alerta"), _previo("Piura", "normal"),
                   _previo("Huánuco", "aviso"), _previo("Tumbes", "emergencia")]
        titulares = [_titular("Cajamarca", "normal"), _titular("La Libertad", "aviso"),
                     _titular("Piura", "normal", prevision=PREVISION), _titular("Huánuco", "alerta"),
                     _titular("Tumbes", "alerta")]
        return _Conexion(titulares=titulares, previos=previos, latido=LATIDO_VIEJO)

    def test_la_primera_corrida_de_las_reglas_nuevas_rehace_la_linea_base_sin_enviar(self):
        conn = self._al_desplegar()
        _, resumen = self.correr(conn, credenciales=json.dumps(INFO))
        # solo la subida de Huánuco: ni "vuelve la calma" en Cajamarca, ni la baja de La Libertad, ni la previsión de Piura
        self.assertEqual([m["notification"]["title"] for m in self.red.fcm()], ["SIFEC: ALERTA en Huánuco"])
        self.assertEqual({z: conn.estado[z]["nivel"] for z in conn.estado},
                         {"Cajamarca": "normal", "La Libertad": "aviso", "Piura": "normal", "Huánuco": "alerta",
                          "Tumbes": "alerta"})
        self.assertEqual(conn.estado["Piura"]["prevision"], PREVISION["clave"])
        self.assertTrue(all(f["pendiente"] is None for f in conn.estado.values()))
        self.assertEqual((resumen["version"], resumen["rebase"]), (2, True))
        self.assertEqual(resumen["silenciados"], [{"zona": "Cajamarca", "nivel": "normal", "tipo": "calma"},
                                                  {"zona": "La Libertad", "nivel": "aviso", "tipo": "baja"},
                                                  {"zona": "Piura", "nivel": "emergencia", "tipo": "prevision"}])
        self.assertEqual(resumen["silenciados_por_tipo"], {"calma": 1, "baja": 1, "prevision": 1})
        self.assertEqual((resumen["anotados"], resumen["por_confirmar"], resumen["pendientes"]), (1, [], []))
        self.assertIn(tarea.AVISO_REBASE, resumen["avisos"])
        self.assertEqual(conn.latido["version"], tarea.VERSION_PUSH)
        # la corrida siguiente, con otra revisión del titular, ya no rehace nada ni repite lo anotado
        for t in conn.titulares:
            t["revisado_en"] = GENERADO + timedelta(minutes=30)
        _, resumen = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual(self.red.pedidos, [])
        self.assertEqual((resumen["rebase"], resumen["silenciados"], resumen["version"]), (False, [], 2))

    def test_al_rehacer_la_linea_base_la_bajada_retenida_no_baja_el_nivel(self):
        # La Libertad al desplegar el 18-12: avisada en alerta por el código anterior, ahora en aviso con el naranja
        # de mañana; la previsión se anota sin enviar y la bajada queda pendiente sin bajar el nivel
        conn = _Conexion(titulares=[_titular("La Libertad", "aviso", prevision=NARANJA_MANANA)],
                         previos=[_previo("La Libertad", "alerta")], latido=LATIDO_VIEJO)
        _, r1 = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual(self.red.pedidos, [])
        self.assertEqual({k: conn.estado["La Libertad"][k] for k in ("nivel", "pendiente", "prevision")},
                         {"nivel": "alerta", "pendiente": "aviso", "prevision": NARANJA_MANANA["clave"]})
        self.assertEqual((r1["rebase"], r1["silenciados"], r1["por_confirmar"]),
                         (True, [{"zona": "La Libertad", "nivel": "alerta", "tipo": "prevision"}], ["La Libertad"]))
        # la revisión siguiente confirma la bajada y la previsión la retiene; al llegar el día no hace falta mensaje
        conn.titulares[0]["revisado_en"] = GENERADO + timedelta(minutes=30)
        _, r2 = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual((self.red.pedidos, r2["retenidas"], r2["rebase"]), ([], ["La Libertad"], False))
        conn.titulares[0].update(nivel="alerta", prevision=None, revisado_en=datetime(2026, 10, 21, 5, 0, tzinfo=timezone.utc))
        self.correr(conn, credenciales=json.dumps(INFO), ahora=datetime(2026, 10, 21, 5, 5, tzinfo=timezone.utc))
        self.assertEqual(self.red.pedidos, [])
        self.assertEqual((conn.estado["La Libertad"]["nivel"], conn.estado["La Libertad"]["pendiente"]), ("alerta", None))

    def test_la_linea_base_espera_un_titular_de_este_codigo(self):
        # tras desplegar, el push corre antes de que haya un titular nuevo (el primero falló o tardó): los
        # titulares son del código anterior (sin insumos.faltan) y no dicen si una bajada es creíble
        conn = self._al_desplegar()
        for t in conn.titulares:
            t.update(faltan=None, prevision=None)
        _, r1 = self.correr(conn, credenciales=json.dumps(INFO))
        # nada se rehízo; la subida de Huánuco sale igual
        self.assertEqual([m["notification"]["title"] for m in self.red.fcm()], ["SIFEC: ALERTA en Huánuco"])
        self.assertEqual((r1["version"], r1["rebase"], r1["silenciados"]), (None, False, []))
        self.assertIn(tarea.AVISO_REBASE_PENDIENTE, r1["avisos"])
        self.assertEqual((conn.estado["Cajamarca"]["nivel"], conn.estado["La Libertad"]["nivel"]), ("emergencia", "alerta"))
        self.assertIsNone(conn.latido["version"])
        # llega el titular nuevo: ahora sí se rehace, sin mensajes
        for t, nuevo in zip(conn.titulares, self._al_desplegar().titulares):
            t.update(faltan=nuevo["faltan"], prevision=nuevo["prevision"], revisado_en=GENERADO + timedelta(minutes=5))
        _, r2 = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual(self.red.pedidos, [])
        self.assertEqual((r2["version"], r2["rebase"], r2["silenciados_por_tipo"]), (2, True, {"calma": 1, "baja": 1, "prevision": 1}))
        self.assertEqual((conn.estado["Cajamarca"]["nivel"], conn.estado["La Libertad"]["nivel"]), ("normal", "aviso"))

    def test_sin_credenciales_la_linea_base_queda_pendiente(self):
        conn = self._al_desplegar()
        _, r1 = self.correr(conn)
        self.assertEqual((self.red.pedidos, conn.params(tarea.SQL_NIVEL), conn.params(tarea.SQL_PREVISION)), ([], [], []))
        self.assertEqual((r1["version"], r1["rebase"]), (None, False))
        # lo que habría enviado: solo la subida (las bajadas y la previsión se anotarían sin enviar)
        self.assertEqual(r1["pendientes"], [{"zona": "Huánuco", "nivel": "alerta", "tipo": "alerta"}])
        _, r2 = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual([m["notification"]["title"] for m in self.red.fcm()], ["SIFEC: ALERTA en Huánuco"])
        self.assertEqual((r2["version"], r2["rebase"]), (2, True))

    def test_al_rehacer_la_linea_base_una_bajada_con_una_fuente_caida_no_se_toca(self):
        conn = _Conexion(titulares=[_titular("Cajamarca", "aviso", faltan=[FALTA_ANA]), _titular("Lima", "sin_dato")],
                         previos=[_previo("Cajamarca", "alerta"), _previo("Lima", "alerta")], latido=LATIDO_VIEJO)
        _, resumen = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual((conn.estado["Cajamarca"]["nivel"], conn.estado["Lima"]["nivel"]), ("alerta", "alerta"))
        self.assertEqual((resumen["rebase"], resumen["silenciados"], self.red.pedidos), (True, [], []))
        # quedan sin juzgar, con la hora (UTC) en que se rehízo la línea base, y el latido lo recuerda
        self.assertEqual(resumen["rebase_pendiente"], {"Cajamarca": "2026-10-20T12:00:00+00:00",
                                                       "Lima": "2026-10-20T12:00:00+00:00"})
        self.assertEqual(conn.latido["rebase_pendiente"], resumen["rebase_pendiente"])
        self.assertTrue(any(a.startswith("línea base nueva: sin juzgar todavía Cajamarca, Lima") for a in resumen["avisos"]))

    def test_al_rehacer_la_linea_base_de_emergencia_a_alerta_con_el_rojo_de_mañana_no_baja(self):
        # Lambayeque al desplegar el 18-12: avisada en emergencia por el código anterior; con las reglas nuevas, alerta
        # hasta el sábado 00:00 y emergencia después. Antes: alerta anotada, previsión silenciada y EMERGENCIA otra vez.
        conn = _Conexion(titulares=[_titular("Lambayeque", "alerta", prevision=ROJO_MANANA)],
                         previos=[_previo("Lambayeque", "emergencia")], latido=LATIDO_VIEJO)
        _, r1 = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual(self.red.pedidos, [])
        self.assertEqual((r1["rebase"], r1["retenidas"], r1["anotados"], r1["rebase_pendiente"]), (True, ["Lambayeque"], 0, {}))
        self.assertEqual(r1["silenciados"], [{"zona": "Lambayeque", "nivel": "emergencia", "tipo": "prevision"}])
        self.assertEqual((conn.estado["Lambayeque"]["nivel"], conn.estado["Lambayeque"]["prevision"]),
                         ("emergencia", ROJO_MANANA["clave"]))
        conn.titulares[0].update(nivel="emergencia", prevision=None, revisado_en=datetime(2026, 10, 21, 5, 0, tzinfo=timezone.utc))
        self.correr(conn, credenciales=json.dumps(INFO), ahora=datetime(2026, 10, 21, 5, 5, tzinfo=timezone.utc))
        self.assertEqual(self.red.pedidos, [])

    # --- zonas que la línea base nueva no pudo juzgar (rebase_pendiente) ---
    def _al_desplegar_con_ana_caida(self):
        """La primera corrida de las reglas nuevas con ANA sin responder: solo la bajada de Lima se puede creer."""
        previos = [_previo("Cajamarca", "emergencia"), _previo("Piura", "emergencia"), _previo("Tumbes", "alerta"),
                   _previo("Lima", "alerta")]
        titulares = [_titular("Cajamarca", "aviso", faltan=[FALTA_ANA]), _titular("Piura", "sin_dato", faltan=[FALTA_ANA]),
                     _titular("Tumbes", "aviso", faltan=[FALTA_ANA]), _titular("Lima", "aviso")]
        return _Conexion(titulares=titulares, previos=previos, latido=LATIDO_VIEJO)

    @staticmethod
    def _revision(conn, niveles: dict, revisado_en, **extra):
        """Otra revisión del titular con todas las fuentes al día."""
        conn.titulares = [_titular(z, n, revisado_en=revisado_en, **extra) for z, n in niveles.items()]

    VUELVE_ANA = {"Cajamarca": "aviso", "Piura": "normal", "Tumbes": "aviso", "Lima": "aviso"}

    def test_la_bajada_que_la_linea_base_no_pudo_juzgar_se_anota_sin_enviar_cuando_vuelve_la_fuente(self):
        conn = self._al_desplegar_con_ana_caida()
        _, r1 = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual((r1["version"], r1["rebase"], r1["silenciados"]), (2, True, [{"zona": "Lima", "nivel": "aviso", "tipo": "baja"}]))
        self.assertEqual(sorted(r1["rebase_pendiente"]), ["Cajamarca", "Piura", "Tumbes"])
        # ANA vuelve 30 min después: las tres bajadas se anotan sin enviar (antes salían juntas al confirmarse)
        self._revision(conn, self.VUELVE_ANA, GENERADO + timedelta(minutes=30))
        _, r2 = self.correr(conn, credenciales=json.dumps(INFO), ahora=AHORA + timedelta(minutes=30))
        self.assertEqual(self.red.pedidos, [])
        self.assertEqual(r2["silenciados"], [{"zona": "Cajamarca", "nivel": "aviso", "tipo": "baja"},
                                             {"zona": "Piura", "nivel": "normal", "tipo": "calma"},
                                             {"zona": "Tumbes", "nivel": "aviso", "tipo": "baja"}])
        self.assertEqual(r2["silenciados_por_tipo"], {"calma": 1, "baja": 2, "prevision": 0})
        self.assertEqual((r2["rebase"], r2["version"], r2["rebase_pendiente"], r2["por_confirmar"]), (False, 2, {}, []))
        self.assertIn("línea base nueva: bajada anotada sin enviar en Cajamarca, Piura, Tumbes (no se pudo juzgar al rehacerla)",
                      r2["avisos"])
        self.assertEqual({z: (f["nivel"], f["pendiente"]) for z, f in conn.estado.items()},
                         {z: (n, None) for z, n in self.VUELVE_ANA.items()})
        # y después nada
        self._revision(conn, self.VUELVE_ANA, GENERADO + timedelta(minutes=60))
        _, r3 = self.correr(conn, credenciales=json.dumps(INFO), ahora=AHORA + timedelta(minutes=60))
        self.assertEqual((self.red.pedidos, r3["silenciados"], r3["rebase_pendiente"]), ([], [], {}))
        self.assertNotIn("silenciados_por_tipo", r3)

    def test_mientras_la_fuente_sigue_caida_la_zona_sigue_esperando(self):
        conn = self._al_desplegar_con_ana_caida()
        _, r1 = self.correr(conn, credenciales=json.dumps(INFO))
        for t in conn.titulares:
            t["revisado_en"] = GENERADO + timedelta(minutes=30)
        _, r2 = self.correr(conn, credenciales=json.dumps(INFO), ahora=AHORA + timedelta(minutes=30))
        self.assertEqual((self.red.pedidos, r2["silenciados"], r2["por_confirmar"]), ([], [], []))
        self.assertEqual(r2["rebase_pendiente"], r1["rebase_pendiente"])      # con la hora de la línea base
        self.assertEqual({z: conn.estado[z]["nivel"] for z in ("Cajamarca", "Piura", "Tumbes")},
                         {"Cajamarca": "emergencia", "Piura": "emergencia", "Tumbes": "alerta"})

    def test_la_zona_sin_juzgar_que_vuelve_a_su_nivel_o_sube_deja_de_esperar(self):
        conn = self._al_desplegar_con_ana_caida()
        self.correr(conn, credenciales=json.dumps(INFO))
        # Cajamarca vuelve a emergencia (lo avisado) y Tumbes sube a emergencia (se avisa); Piura sigue sin datos
        conn.titulares = [_titular("Cajamarca", "emergencia", revisado_en=GENERADO + timedelta(minutes=30)),
                          _titular("Tumbes", "emergencia", revisado_en=GENERADO + timedelta(minutes=30)),
                          _titular("Piura", "sin_dato", faltan=[FALTA_ANA], revisado_en=GENERADO + timedelta(minutes=30))]
        _, r2 = self.correr(conn, credenciales=json.dumps(INFO), ahora=AHORA + timedelta(minutes=30))
        self.assertEqual([m["notification"]["title"] for m in self.red.fcm()], ["SIFEC: EMERGENCIA en Tumbes"])
        self.assertEqual(list(r2["rebase_pendiente"]), ["Piura"])
        # después Cajamarca baja a aviso: ya no es cosa de la línea base y se avisa como siempre, confirmada
        for minutos in (60, 90):
            self._revision(conn, {"Cajamarca": "aviso"}, GENERADO + timedelta(minutes=minutos))
            _, r = self.correr(conn, credenciales=json.dumps(INFO), ahora=AHORA + timedelta(minutes=minutos))
        self.assertEqual([m["notification"]["title"] for m in self.red.fcm()], ["SIFEC: Cajamarca baja a AVISO"])
        self.assertEqual((r["silenciados"], list(r["rebase_pendiente"])), ([], ["Piura"]))

    def test_la_zona_sin_juzgar_deja_de_esperar_a_las_24_horas(self):
        conn = self._al_desplegar_con_ana_caida()
        self.correr(conn, credenciales=json.dumps(INFO))
        # ANA no volvió en todo el día: la lista caduca y la bajada se avisa como siempre, confirmada
        despues = AHORA + timedelta(hours=tarea.REBASE_PENDIENTE_H, minutes=5)
        titulos = []
        for minutos in (0, 30, 60):
            self._revision(conn, self.VUELVE_ANA, despues + timedelta(minutes=minutos - 5))
            _, r = self.correr(conn, credenciales=json.dumps(INFO), ahora=despues + timedelta(minutes=minutos))
            self.assertEqual((r["rebase_pendiente"], r["silenciados"]), ({}, []))
            titulos.append(sorted(m["notification"]["title"] for m in self.red.fcm()))
        self.assertEqual(titulos, [[], ["SIFEC: Cajamarca baja a AVISO", "SIFEC: Tumbes baja a AVISO",
                                        "SIFEC: vuelve la calma en Piura"], []])

    def test_sin_credenciales_la_zona_sin_juzgar_sigue_esperando(self):
        conn = self._al_desplegar_con_ana_caida()
        _, r1 = self.correr(conn, credenciales=json.dumps(INFO))
        self._revision(conn, self.VUELVE_ANA, GENERADO + timedelta(minutes=30))
        _, r2 = self.correr(conn, ahora=AHORA + timedelta(minutes=30))
        self.assertEqual((r2["rebase_pendiente"], r2["silenciados"], self.red.pedidos), (r1["rebase_pendiente"], [], []))
        self.assertEqual(conn.estado["Piura"]["nivel"], "emergencia")
        _, r3 = self.correr(conn, credenciales=json.dumps(INFO), ahora=AHORA + timedelta(minutes=35))
        self.assertEqual((self.red.pedidos, r3["rebase_pendiente"], len(r3["silenciados"])), ([], {}, 3))

    def test_una_zona_sin_juzgar_con_la_bajada_retenida_sigue_el_camino_de_siempre(self):
        conn = self._al_desplegar_con_ana_caida()
        self.correr(conn, credenciales=json.dumps(INFO))
        conn.estado["Tumbes"]["prevision"] = NARANJA_MANANA["clave"]
        # ANA vuelve y Tumbes está en aviso con el naranja de mañana: la bajada espera su confirmación y la retención
        for minutos in (30, 60):
            self._revision(conn, {"Tumbes": "aviso"}, GENERADO + timedelta(minutes=minutos), prevision=NARANJA_MANANA)
            _, r = self.correr(conn, credenciales=json.dumps(INFO), ahora=AHORA + timedelta(minutes=minutos))
            self.assertEqual((self.red.pedidos, r["silenciados"]), ([], []))
            self.assertNotIn("Tumbes", r["rebase_pendiente"])
            self.assertEqual((conn.estado["Tumbes"]["nivel"], conn.estado["Tumbes"]["pendiente"]), ("alerta", "aviso"))
        self.assertEqual(r["retenidas"], ["Tumbes"])

    def test_una_zona_avisada_sin_titular_fresco_tambien_espera(self):
        conn = _Conexion(titulares=[_titular("Lima", "aviso")], previos=[_previo("Lima", "aviso"), _previo("Piura", "emergencia")],
                         latido=LATIDO_VIEJO)
        _, r1 = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual((r1["rebase"], list(r1["rebase_pendiente"])), (True, ["Piura"]))
        self._revision(conn, {"Piura": "normal"}, GENERADO + timedelta(minutes=30))
        _, r2 = self.correr(conn, credenciales=json.dumps(INFO), ahora=AHORA + timedelta(minutes=30))
        self.assertEqual((self.red.pedidos, r2["silenciados"]), ([], [{"zona": "Piura", "nivel": "normal", "tipo": "calma"}]))

    def test_rebase_pendiente_del_latido_ilegible_o_caducado(self):
        hace_1h = "2026-10-20T11:00:00+00:00"
        for fila, esperado in ((None, {}), (("2",), {}), (("2", None), {}), (("2", "x"), {}), (("2", []), {}),
                               (("2", {"Piura": "nada"}), {}), (("2", {"Piura": None}), {}),
                               (("2", {"Piura": hace_1h}), {"Piura": hace_1h}),
                               (("2", json.dumps({"Piura": hace_1h})), {"Piura": hace_1h}),
                               (("2", {"Piura": "2026-10-19T12:00:00+00:00"}), {"Piura": "2026-10-19T12:00:00+00:00"}),
                               (("2", {"Piura": "2026-10-19T11:59:00+00:00"}), {}),          # hace más de 24 h
                               (("2", {"Piura": "2026-10-20T07:00:00"}), {"Piura": "2026-10-20T07:00:00"})):  # sin zona: UTC
            self.assertEqual(tarea._rebase_pendiente(fila, AHORA), esperado, fila)

    def test_con_fcm_caido_la_linea_base_queda_hecha_y_la_subida_sale_despues(self):
        conn = self._al_desplegar()
        _, r1 = self.correr(conn, credenciales=json.dumps(INFO), red=_Red(fallas=[_http_error(503)]))
        self.assertEqual((r1["version"], r1["rebase"], r1["fallas"]), (2, True, ["envio"]))
        self.assertEqual(r1["pendientes"], [{"zona": "Huánuco", "nivel": "alerta", "tipo": "alerta"}])
        self.assertEqual(conn.estado["Cajamarca"]["nivel"], "normal")
        _, r2 = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual([m["notification"]["title"] for m in self.red.fcm()], ["SIFEC: ALERTA en Huánuco"])
        self.assertFalse(r2["rebase"])

    def test_un_latido_sin_version_de_un_worker_viejo_vuelve_a_rehacer_la_linea_base(self):
        # un worker con el código anterior escribe el latido del push: la corrida siguiente rehace la línea base otra
        # vez y una previsión nueva de ese momento se anota sin enviar
        conn = _Conexion(titulares=[_titular("Cajamarca", "normal")], previos=[_previo("Cajamarca", "normal")])
        self.correr(conn, credenciales=json.dumps(INFO))
        conn.latido = dict(LATIDO_VIEJO)
        conn.titulares[0]["prevision"] = PREVISION
        _, resumen = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual(self.red.pedidos, [])
        self.assertEqual((resumen["rebase"], resumen["silenciados_por_tipo"]), (True, {"calma": 0, "baja": 0, "prevision": 1}))
        self.assertEqual(conn.estado["Cajamarca"]["prevision"], PREVISION["clave"])

    def test_sin_latido_previo_tambien_se_rehace(self):
        # una BD nueva: ninguna fila en latido; las alertas vigentes se avisan igual
        conn = _Conexion(titulares=[_titular("Cajamarca", "alerta"), _titular("Piura", "normal", prevision=PREVISION)],
                         latido=None)
        _, resumen = self.correr(conn, credenciales=json.dumps(INFO))
        self.assertEqual([m["notification"]["title"] for m in self.red.fcm()], ["SIFEC: ALERTA en Cajamarca"])
        self.assertEqual((resumen["version"], resumen["rebase"]), (2, True))

    def test_sin_migracion_no_hay_linea_base_que_rehacer(self):
        conn, resumen = self.correr(_Conexion(migrada=False, latido=LATIDO_VIEJO), credenciales=json.dumps(INFO))
        self.assertEqual((resumen["version"], resumen["rebase"]), (tarea.VERSION_PUSH, False))


# ---------------------------------------------------------------------------------------
# Modo de prueba
# ---------------------------------------------------------------------------------------
class TestPrueba(unittest.TestCase):
    def setUp(self):
        tarea._token_cache.update(token=None, vence=0.0, correo=None)
        self.addCleanup(tarea._token_cache.update, token=None, vence=0.0, correo=None)

    def _correr(self, credenciales, zona="cajamarca", red=None):
        red = red or _Red()
        ajustes = types.SimpleNamespace(credenciales=credenciales, proyecto="")
        salida = io.StringIO()
        with mock.patch.object(tarea, "ajustes_push", lambda: ajustes), mock.patch.object(tarea, "_firmar", lambda i, c: "x"), \
                mock.patch("sys.stdout", salida):
            codigo = tarea.prueba(zona, abrir=red, ahora=AHORA)
        return codigo, salida.getvalue(), red

    def test_sin_credenciales_no_envia_y_lo_dice(self):
        codigo, salida, red = self._correr("")
        self.assertEqual((codigo, red.pedidos), (2, []))
        self.assertIn(tarea.AVISO_SIN_CREDENCIALES, salida)

    def test_envia_al_tema_de_la_zona(self):
        codigo, salida, red = self._correr(json.dumps(INFO), zona="madre de dios")
        self.assertEqual(codigo, 0)
        [m] = red.fcm()
        self.assertEqual(m["topic"], "zona_madre_de_dios")
        self.assertNotIn("condition", m)
        self.assertEqual(m["notification"]["title"], "SIFEC: prueba en Madre de Dios")
        self.assertIn("07:00", m["notification"]["body"])          # hora de Perú
        self.assertEqual(m["data"]["ruta"], "/alertas")
        self.assertIn("zona_madre_de_dios", salida)
        self.assertIn("projects/appsimpac/messages/1", salida)

    def test_falla_devuelve_1(self):
        codigo, salida, red = self._correr(json.dumps(INFO), red=_Red(fallas=[_http_error(404)]))
        self.assertEqual(codigo, 1)
        self.assertIn("HTTP 404", salida)

    def test_main_sin_argumentos_corre_la_tarea(self):
        with mock.patch.object(tarea, "actualizar", lambda: {"ok": 1}) as _, mock.patch("sys.stdout", io.StringIO()):
            self.assertEqual(tarea.main([]), 0)


if __name__ == "__main__":
    unittest.main()
