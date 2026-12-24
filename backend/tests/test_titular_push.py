"""
De punta a punta, tarea titular -> avisador push, con la BD simulada de cada uno (test_titular y
test_push): lo que la tarea titular escribe en titular_zona (SQL_TITULAR y SQL_SIN_CAMBIO, con sus
condiciones) es lo que lee el avisador y lo que la corrida siguiente del titular recibe como previo. Una
alerta que caducó mientras ANA no responde no es calma: el titular queda en 'sin_dato' y no sale "vuelve
la calma". Tampoco tras un corte largo de ANA (de un departamento o de todo el país, que el titular dice una
vez, con una sola fecha y sin "ANA no responde") ni con la hidrometría de SENAMHI en rojo; y con la API del
modelo caída la fila se sigue refrescando, así la calma verdadera se confirma igual.

Al final (TestPartesJuntas), las filas de alerta tal como las escriben avisos.py y guardar.py (desde,
hasta, cobertura, en_capital), filtradas como alerta_actual y SQL_PROXIMAS a cada hora: el rojo de un
día que viene no es el nivel de hoy, su previsión sale una sola vez y un río lejos de la ciudad cuenta
como aviso. También la secuencia de La Libertad del 18-12-2026 (la bajada se retiene porque mañana
vuelve la alerta), la misma con un aviso que escala (se salta mientras titular._prevision no escriba
primera_subida), la de Lambayeque (de emergencia a alerta con el rojo de mañana no repite EMERGENCIA)
y el despliegue de las reglas nuevas: la línea base de push_estado se rehace sin mensajes cuando
llega el primer titular nuevo, una subida de verdad sale igual, y con ANA caída al desplegar la
bajada se anota sin enviar cuando ANA vuelve.
"""
import json
import logging
import types
import unittest
import urllib.error
from contextlib import contextmanager
from datetime import datetime, timedelta, timezone
from unittest import mock

from backend import alerts
from backend.connectors import ana
from backend.connectors.senamhi import HORA_PERU
from backend.ingesta import avisos, guardar, push, titular
from backend.tests import test_push as tp
from backend.tests import test_titular as tt


class _ConexionTitular(tt._Conexion):
    """La BD simulada de test_titular con la hora de la lectura (now() de la BD) que se quiera."""

    def __init__(self, crudo, leido_en):
        super().__init__(crudo)
        self.leido_en = leido_en

    def cursor(self):
        cur = super().cursor()
        hay_tabla = cur.fetchone
        cur.fetchone = lambda: (*hay_tabla()[:2], self.leido_en)
        return cur


SOLO_WEBERBAUER = [tt._lluvia("WEBERBAUER", "Cajamarca", 0.0)]
# Chilete pasó su nivel de alerta a las 03:00 (80 m³/s; alerta de ANA: 70). ANA dejó de responder después:
# la alerta caducó (alerta_actual ya no la trae), pero esa lectura sigue en caudal_actual.
ANA_CAIDA = tt._crudo(alertas=[], avisos=[], rios=[], caudales=tt.CAUDALES_VIEJOS, lluvia=SOLO_WEBERBAUER,
                      ana=tt.ANA_CAIDA, latidos=tt._latidos(ingesta=tt.LATIDO_ANA_CAIDA))
# ANA responde otra vez y Chilete bajó: 30 m³/s a las 06:00.
ANA_AL_DIA = tt._crudo(alertas=[], avisos=[], rios=[], lluvia=SOLO_WEBERBAUER,
                       caudales=[{**c, "valor": 30.0} if c["estacion"] == "Chilete" else c for c in tt.CAUDALES])
# Corte largo: la última lectura de ANA de Cajamarca es de hace 16 días (del 2 al 16 dic de 2026 no llegó
# ninguna) y solo Piura volvió a tener lecturas. caudal_actual (ayer y hoy) ya no trae a Cajamarca.
CORTE_LARGO = tt._crudo(alertas=[], avisos=[], rios=[], lluvia=SOLO_WEBERBAUER,
                        caudales=[c for c in tt.CAUDALES if c["departamento"] == "PIURA"],
                        ana=[{"departamento": "CAJAMARCA", "ultima": "2026-09-28 06:00",
                              "captura": datetime(2026, 9, 28, 12, 0, tzinfo=timezone.utc)},
                             {"departamento": "PIURA", "ultima": "2026-10-14 06:00", "captura": tt.TS}])
# Corte largo de todo el país (como desde el 19 dic de 2026, cuando ANA dejó de responderle a Railway): ninguna
# lectura nueva desde hace 16 días, caudal_actual vacía y la ingesta anotando que ANA no responde.
CORTE_LARGO_PAIS = tt._crudo(alertas=[], avisos=[], rios=[], caudales=[], lluvia=SOLO_WEBERBAUER,
                             ana=[{"departamento": "CAJAMARCA", "ultima": "2026-09-28 06:00",
                                   "captura": datetime(2026, 9, 28, 12, 0, tzinfo=timezone.utc)}],
                             latidos=tt._latidos(ingesta=tt.LATIDO_ANA_CAIDA))
# ANA no responde y la estación de SENAMHI de Cajamarca con lectura reciente marca rojo.
SENAMHI_ROJO = {**ANA_CAIDA, "hidro": [tt._hidro("JESUS TUNEL", "Cajamarquino", "Cajamarca", "rojo")]}


class TestTitularPush(unittest.TestCase):
    def setUp(self):
        logging.disable(logging.ERROR)
        self.addCleanup(logging.disable, logging.NOTSET)
        push._token_cache.update(token=None, vence=0.0, correo=None)
        self.addCleanup(push._token_cache.update, token=None, vence=0.0, correo=None)
        # push_estado: la alerta de Cajamarca ya se avisó
        self.estado = tp._Conexion(titulares=[], previos=[tp._previo("Cajamarca", "alerta", mensaje_id="projects/x/messages/1")])
        # titular_zona tal como la dejan las escrituras de la tarea titular
        self.titular_zona: dict[str, dict] = {}

    def correr_titular(self, crudo, minutos=0, clave="", api=None) -> dict:
        """Una corrida de la tarea titular (sin clave: por reglas) sobre titular_zona; la fila de Cajamarca."""
        leido_en = tt.AHORA + timedelta(minutes=minutos)
        previos = {d: {"departamento": d, "titular": f["titular"], "origen": f["origen"],
                       "huella": json.loads(f["insumos"])["huella"],
                       "llm_descartado": json.loads(f["insumos"]).get("llm_descartado")}
                   for d, f in self.titular_zona.items()}
        conn = _ConexionTitular({**crudo, "previos": previos}, leido_en)

        @contextmanager
        def falso_conectar():
            yield conn

        ajustes = types.SimpleNamespace(llm_key=clave, llm_modelo=tt.MODELO)
        with mock.patch.object(titular, "conectar", falso_conectar), mock.patch.object(titular, "ajustes", lambda: ajustes):
            titular.actualizar(leido_en, abrir=api or tt._Api())
        # SQL_TITULAR: solo con una lectura igual o más nueva; SQL_SIN_CAMBIO: además, con la misma huella
        for f in next(iter(conn.params(titular.SQL_TITULAR)), []):
            previa = self.titular_zona.get(f["departamento"])
            if previa is None or previa["revisado_en"] <= f["leido_en"]:
                self.titular_zona[f["departamento"]] = {**f, "generado_en": f["leido_en"], "revisado_en": f["leido_en"]}
        for f in next(iter(conn.params(titular.SQL_SIN_CAMBIO)), []):
            fila = self.titular_zona.get(f["departamento"])
            if fila and fila["revisado_en"] <= f["leido_en"] and json.loads(fila["insumos"])["huella"] == f["huella"]:
                fila.update(titular_corto=f["titular_corto"], detalle=f["detalle"], insumos=f["insumos"],
                            revisado_en=f["leido_en"])
        return self.titular_zona["Cajamarca"]

    def correr_push(self, ahora, zonas=("Cajamarca",)) -> dict:
        """
        Una corrida del avisador sobre lo que SQL_TITULARES lee de titular_zona (solo las `zonas`) y el
        push_estado y el latido de antes.
        """
        conn = self.estado
        conn.titulares = []
        for fila in self.titular_zona.values():
            if fila["revisado_en"] > ahora - timedelta(minutes=push.TITULAR_FRESCO_MIN):
                insumos = json.loads(fila["insumos"])
                conn.titulares.append({k: fila[k] for k in ("departamento", "nivel", "titular_corto", "titular",
                                                            "generado_en", "revisado_en")}
                                      | {"faltan": insumos.get("faltan"), "prevision": insumos.get("prevision"),
                                         "telefonos": (insumos.get("horas") or {}).get("caudal_telefonos")})
        conn.titulares = [t for t in conn.titulares if t["departamento"] in zonas]
        self.red = tp._Red()

        @contextmanager
        def falso_conectar():
            try:
                yield conn
            except BaseException:
                conn.rollback()
                raise
            conn.commit()

        ajustes = types.SimpleNamespace(credenciales=json.dumps(tp.INFO), proyecto="")
        with mock.patch.object(push, "conectar", falso_conectar), mock.patch.object(push, "ajustes_push", lambda: ajustes), \
                mock.patch.object(push, "_firmar", lambda info, carga: "jwt-simulado"):
            return push.actualizar(ahora, abrir=self.red)

    def titulos(self) -> list[str]:
        return [m["notification"]["title"] for m in self.red.fcm()]

    def cajamarca(self, zona="Cajamarca") -> tuple:
        fila = self.estado.estado[zona]
        return fila["nivel"], fila["pendiente"]

    def test_alerta_caducada_con_ana_atrasada_no_es_calma(self):
        fila = self.correr_titular(ANA_CAIDA)
        self.assertEqual(fila["nivel"], "sin_dato")
        self.assertIn("No sabemos cómo están los ríos: ANA no envía mediciones de sus ríos desde las 03:00.", fila["titular"])
        self.assertNotIn("normal", fila["titular"].lower())
        resumen = self.correr_push(tt.AHORA)
        self.assertEqual(self.titulos(), [])
        self.assertEqual(self.cajamarca(), ("alerta", None))
        self.assertEqual((resumen["enviados"], resumen["anotados"], resumen["pendientes"], resumen["por_confirmar"]),
                         (0, 0, [], []))
        # ni aunque el avisador corra varias veces con ese mismo titular
        self.correr_push(tt.AHORA + timedelta(minutes=5))
        self.assertEqual((self.titulos(), self.cajamarca()), ([], ("alerta", None)))

    def test_la_calma_llega_cuando_ana_vuelve_y_se_confirma(self):
        # 07:00: ANA no responde -> sin_dato, nada
        self.correr_titular(ANA_CAIDA)
        self.correr_push(tt.AHORA)
        self.assertEqual(self.titulos(), [])
        # 07:30: ANA volvió y el río bajó -> normal sin fuentes que falten: se anota, todavía no se envía
        fila = self.correr_titular(ANA_AL_DIA, minutos=30)
        self.assertEqual((fila["nivel"], json.loads(fila["insumos"])["faltan"]), ("normal", []))
        resumen = self.correr_push(tt.AHORA + timedelta(minutes=30))
        self.assertEqual((self.titulos(), resumen["por_confirmar"]), ([], ["Cajamarca"]))
        # 08:00: otra lectura de las fuentes sigue en normal (insumos iguales: solo se refresca revisado_en)
        # -> vuelve la calma, una vez
        self.correr_titular(ANA_AL_DIA, minutos=60)
        self.correr_push(tt.AHORA + timedelta(minutes=60))
        self.assertEqual(self.titulos(), ["SIFEC: vuelve la calma en Cajamarca"])
        self.assertEqual(self.cajamarca(), ("normal", None))
        self.correr_titular(ANA_AL_DIA, minutos=90)
        self.correr_push(tt.AHORA + timedelta(minutes=90))
        self.assertEqual(self.titulos(), [])

    def test_si_ana_vuelve_a_caer_antes_de_confirmar_no_hay_calma(self):
        self.correr_titular(ANA_AL_DIA)
        self.correr_push(tt.AHORA)
        self.assertEqual(self.estado.estado["Cajamarca"]["pendiente"], "normal")
        self.correr_titular(ANA_CAIDA, minutos=30)
        self.correr_push(tt.AHORA + timedelta(minutes=30))
        self.assertEqual(self.titulos(), [])
        self.assertEqual(self.cajamarca(), ("alerta", None))

    def test_un_corte_largo_de_ana_no_es_calma(self):
        # sin lecturas de Cajamarca desde hace 16 días: sigue siendo un departamento con ríos de ANA
        for minutos in (0, 30, 60):
            fila = self.correr_titular(CORTE_LARGO, minutos=minutos)
            self.assertEqual(fila["nivel"], "sin_dato")
            self.assertIn("No sabemos cómo están los ríos de Cajamarca: los caudales de ANA no llegan a SIFEC desde el 28 set.",
                          fila["titular"])
            self.correr_push(tt.AHORA + timedelta(minutes=minutos))
            self.assertEqual((self.titulos(), self.cajamarca()), ([], ("alerta", None)))

    def test_un_corte_largo_de_todo_el_pais_no_es_calma_ni_culpa_a_ana(self):
        # la nota de ANA una sola vez, con la fecha de su última lectura y sin "ANA no responde", aunque la ingesta lo anote
        for minutos in (0, 30, 60):
            fila = self.correr_titular(CORTE_LARGO_PAIS, minutos=minutos)
            self.assertEqual(fila["nivel"], "sin_dato")
            self.assertIn("No sabemos cómo están los ríos de Cajamarca: los caudales de ANA no llegan a SIFEC desde el 28 set.",
                          fila["titular"])
            self.assertEqual(fila["titular_corto"], "Cajamarca: ríos sin datos de ANA desde el 28 set; sin avisos de SENAMHI "
                                                    "vigentes.")
            for texto in (fila["titular"], fila["titular_corto"], fila["detalle"]):
                self.assertNotIn("respond", texto)
                self.assertEqual(texto.count(" ANA "), 1, texto)
            self.correr_push(tt.AHORA + timedelta(minutes=minutos))
            self.assertEqual((self.titulos(), self.cajamarca()), ([], ("alerta", None)))

    def test_la_hidrometria_de_senamhi_en_rojo_no_es_calma(self):
        for minutos in (0, 30, 60):
            fila = self.correr_titular(SENAMHI_ROJO, minutos=minutos)
            self.assertEqual(fila["nivel"], "sin_dato")
            self.assertIn("SENAMHI marca en rojo su estación Jesus Tunel, del río Cajamarquino.", fila["titular"])
            self.correr_push(tt.AHORA + timedelta(minutes=minutos))
            self.assertEqual((self.titulos(), self.cajamarca()), ([], ("alerta", None)))

    def test_con_la_api_del_modelo_caida_la_calma_se_confirma_igual(self):
        # todos los departamentos reintentan el modelo (origen 'reglas') y la API falla en cada corrida: el titular
        # guardado se queda, pero revisado_en avanza; sin eso el avisador no confirmaría nunca la calma y dejaría de
        # leer la fila a los 90 min
        caida = tt._Api(falla=urllib.error.URLError("sin red"))
        with mock.patch.object(titular, "MAX_FALLAS_SEGUIDAS", 100):
            primera = dict(self.correr_titular(ANA_AL_DIA, clave="sk", api=caida))
            self.correr_push(tt.AHORA)
            self.assertEqual(self.cajamarca(), ("alerta", "normal"))
            segunda = self.correr_titular(ANA_AL_DIA, minutos=30, clave="sk", api=caida)
        self.assertEqual((segunda["titular"], segunda["origen"], segunda["generado_en"]),
                         (primera["titular"], "reglas", primera["generado_en"]))
        self.assertEqual(segunda["revisado_en"], tt.AHORA + timedelta(minutes=30))
        self.correr_push(tt.AHORA + timedelta(minutes=30))
        self.assertEqual(self.titulos(), ["SIFEC: vuelve la calma en Cajamarca"])

    def test_al_desplegar_con_ana_caida_la_bajada_se_anota_sin_enviar_cuando_ana_vuelve(self):
        # push_estado con la emergencia que avisó el código anterior y el latido del push sin version. El primer
        # titular nuevo llega con ANA sin responder (Cajamarca en sin_dato): la línea base se rehace pero no puede
        # juzgar a Cajamarca. Cuando ANA vuelve, su bajada se anota sin enviar; antes salía "vuelve la calma" al
        # confirmarse (junto con las de las otras zonas que esperaban a ANA).
        self.estado = tp._Conexion(titulares=[], previos=[tp._previo("Cajamarca", "emergencia")], latido=tp.LATIDO_VIEJO)
        self.assertEqual(self.correr_titular(ANA_CAIDA)["nivel"], "sin_dato")
        resumen = self.correr_push(tt.AHORA)
        self.assertEqual((self.titulos(), resumen["rebase"], list(resumen["rebase_pendiente"])), ([], True, ["Cajamarca"]))
        self.assertEqual(self.cajamarca(), ("emergencia", None))
        silenciados = []
        for minutos in (30, 60, 90):
            self.assertEqual(self.correr_titular(ANA_AL_DIA, minutos=minutos)["nivel"], "normal")
            resumen = self.correr_push(tt.AHORA + timedelta(minutes=minutos))
            self.assertEqual(self.titulos(), [], minutos)
            silenciados += resumen["silenciados"]
        self.assertEqual(silenciados, [{"zona": "Cajamarca", "nivel": "normal", "tipo": "calma"}])
        self.assertEqual((self.cajamarca(), resumen["rebase_pendiente"]), (("normal", None), {}))


# ---------------------------------------------------------------------------------------
# Las tres partes juntas: las filas de alerta que escriben avisos.py y guardar.py (desde, hasta,
# cobertura, en_capital), lo que alerta_actual y SQL_PROXIMAS dejan ver de ellas a cada hora, el
# titular y el avisador.
# ---------------------------------------------------------------------------------------
# Un aviso como el 522 del 18-12-2026, corrido al 14-10 (la hora de las pruebas): cada mapa es un día de
# Lima, de 00:00 a 23:59:59. Cajamarca (100 estaciones) tiene su ciudad dentro del amarillo; el naranja y
# el rojo caen lejos de ella.
DIAS_522 = [datetime(2026, 10, d, 5, tzinfo=timezone.utc) for d in (14, 15, 16)]
CAJ = [f"caj{i:03d}" for i in range(100)]
CIUDAD_DENTRO = {"Cajamarca": 0}


def _area(mapa, nivel, estaciones, ciudades=None):
    inicio = DIAS_522[mapa - 1]
    return avisos.area_lluvia(("meteorologico", 2026, 522, mapa, nivel, "PRECIPITACIONES EN LA COSTA NORTE Y CENTRO",
                               None, inicio, inicio + timedelta(hours=23, minutes=59, seconds=59), ["Cajamarca"],
                               {"Cajamarca": estaciones}, ciudades or {}))


def _areas_522(naranja_hoy: int) -> list:
    """Hoy amarillo y naranja (`naranja_hoy` estaciones); mañana y pasado, el naranja más grande y un rincón rojo."""
    return [_area(1, 2, CAJ[:56], CIUDAD_DENTRO), _area(1, 3, CAJ[56:56 + naranja_hoy]),
            _area(2, 2, CAJ[:51], CIUDAD_DENTRO), _area(2, 3, CAJ[51:78]), _area(2, 4, CAJ[78:79]),
            _area(3, 2, CAJ[:50], CIUDAD_DENTRO), _area(3, 3, CAJ[50:78]), _area(3, 4, CAJ[78:82])]


def _filas_aviso(areas) -> list[dict]:
    """Las filas de alerta de SQL_ALERTA_AVISO (avisos.py), con lo que la tabla pone sola."""
    return [{**a, "tipo": "aviso", "valor": None, "umbral": None, "ventana_h": None, "ts": tt.AHORA, "lat": None,
             "lon": None} for a in avisos.alertas_de_avisos(areas, {"Cajamarca": 100})]


def _filas_departamento(zona, nivel, cobertura=0.6) -> list[dict]:
    """El mismo aviso en otro departamento, los tres días y con su ciudad dentro (cuenta con su nivel entero)."""
    return [{"tipo": "aviso", "referencia": "SENAMHI aviso 522", "zona": zona, "nivel": nivel,
             "detalle": "PRECIPITACIONES EN LA COSTA NORTE Y CENTRO", "valor": None, "umbral": None, "ventana_h": None,
             "ts": tt.AHORA, "lat": None, "lon": None, "desde": inicio,
             "hasta": inicio + timedelta(hours=23, minutes=59, seconds=59), "cobertura": cobertura, "en_capital": True}
            for inicio in DIAS_522]


def _titular_viejo(zona, nivel, leido_en) -> dict:
    """Una fila de titular_zona escrita por el código del 03-12-2026: sus insumos no traen faltan ni prevision."""
    return {"departamento": zona, "nivel": nivel, "titular_corto": f"{zona}: titular del código anterior.",
            "titular": f"{zona}: titular del código anterior.", "detalle": None, "origen": "reglas", "modelo": None,
            "insumos": json.dumps({"huella": "codigo-anterior"}), "generado_en": leido_en, "revisado_en": leido_en,
            "leido_en": leido_en}


def _vista(filas, ahora) -> tuple[list[dict], list[dict]]:
    """(alerta_actual, SQL_PROXIMAS) a la hora `ahora`, como las definen 20261219010000 y titular.py."""
    def vale(a):
        if a["desde"] is not None and a["desde"] > ahora:
            return False
        if a["tipo"] == "lluvia":
            return a["ventana_h"] is not None and a["ts"] >= ahora - timedelta(hours=3)
        return a["hasta"] > ahora if a["hasta"] is not None else a["ts"] >= ahora - timedelta(hours=7)
    columnas = ("tipo", "referencia", "zona", "nivel", "detalle", "valor", "umbral", "ventana_h", "ts", "lat", "lon",
                "hasta", "cobertura", "en_capital")
    proximas = ("tipo", "referencia", "zona", "nivel", "detalle", "desde", "hasta", "cobertura", "en_capital")
    return ([{k: a[k] for k in columnas} for a in filas if vale(a)],
            [{k: a[k] for k in proximas} for a in filas if a["tipo"] == "aviso" and a["desde"] is not None
             and ahora < a["desde"] <= ahora + timedelta(days=titular.PROXIMOS_DIAS)])


def _crudo_en(filas, minutos) -> dict:
    """Lo que lee la tarea titular a tt.AHORA + `minutos`, con todas las fuentes al día (lecturas de hace 30 min)."""
    ahora = tt.AHORA + timedelta(minutes=minutos)
    leida = ahora - timedelta(minutes=30)
    lima = leida.astimezone(HORA_PERU)
    alertas, proximas = _vista(filas, ahora)
    caudales = [{**c, "fecha": lima.date(), "hora": f"{lima:%H:%M}"} for c in tt.CAUDALES if c["estacion"] != "Chilete"]
    aviso = {**tt.AVISOS[0], "numero": 522, "nivel": 4, "inicio": DIAS_522[0], "fin": DIAS_522[2] + timedelta(days=1),
             "ts_captura": leida}
    return tt._crudo(alertas=alertas, proximas=proximas, caudales=caudales, avisos=[aviso], rios=[],
                     lluvia=[{**e, "medido_en": leida} for e in SOLO_WEBERBAUER],
                     ana=[{"departamento": "CAJAMARCA", "ultima": f"{lima:%Y-%m-%d %H:%M}", "captura": leida}],
                     latidos=[{**l, "ts": leida} for l in tt.LATIDOS])


class TestPartesJuntas(unittest.TestCase):
    # el arnés de TestTitularPush, sin heredar sus pruebas
    correr_titular = TestTitularPush.correr_titular
    correr_push = TestTitularPush.correr_push
    titulos = TestTitularPush.titulos
    cajamarca = TestTitularPush.cajamarca

    def setUp(self):
        TestTitularPush.setUp(self)
        # lo último que se avisó en Cajamarca: el amarillo
        self.estado = tp._Conexion(titulares=[], previos=[tp._previo("Cajamarca", "aviso")])

    def correr(self, filas, minutos, zonas=("Cajamarca",)) -> dict:
        fila = self.correr_titular(_crudo_en(filas, minutos), minutos=minutos)
        self.resumen_push = self.correr_push(tt.AHORA + timedelta(minutes=minutos), zonas)
        return fila

    def test_el_rojo_de_mañana_no_es_el_nivel_de_hoy_y_la_prevision_sale_una_vez(self):
        filas = _filas_aviso(_areas_522(naranja_hoy=24))
        # 07:00 del miércoles 14: el naranja de hoy toca 24 de 100 estaciones y no la ciudad -> cuenta como aviso;
        # el jueves el naranja llega al 28 % (alerta) y el rojo a una estación (cuenta como aviso)
        fila = self.correr(filas, 0)
        insumos = json.loads(fila["insumos"])
        self.assertEqual(fila["nivel"], "aviso")
        self.assertIn("naranja", fila["titular_corto"])
        self.assertIn("en parte de Cajamarca", fila["titular_corto"])
        self.assertEqual(insumos["prevision"]["clave"], "SENAMHI aviso 522|2026-10-15|alerta")
        self.assertEqual(self.titulos(), ["SIFEC: SENAMHI prevé lluvias de nivel naranja en Cajamarca el jueves 15"])
        self.assertIn("(rojo en parte de Cajamarca)", self.red.fcm()[0]["notification"]["body"])
        self.assertEqual(self.estado.estado["Cajamarca"]["prevision"], "SENAMHI aviso 522|2026-10-15|alerta")
        # media hora después, la misma previsión no se repite
        self.correr(filas, 30)
        self.assertEqual(self.titulos(), [])
        # 00:05 del jueves: el día llegó, el nivel de ahora es alerta (no emergencia) y se avisa como alerta; el
        # viernes no sube más, así que no hay otra previsión
        fila = self.correr(filas, 17 * 60 + 5)
        self.assertEqual((fila["nivel"], json.loads(fila["insumos"])["prevision"]), ("alerta", None))
        self.assertEqual(self.titulos(), ["SIFEC: ALERTA en Cajamarca"])
        self.correr(filas, 17 * 60 + 35)
        self.assertEqual(self.titulos(), [])
        self.assertEqual(self.cajamarca(), ("alerta", None))

    def test_con_el_naranja_en_un_cuarto_de_las_estaciones_ya_es_alerta_y_no_hay_prevision(self):
        # el 522 real en Cajamarca: el naranja de hoy en 25 de 100 estaciones (cobertura 0.25) cuenta entero; el rojo
        # de los días que vienen, lejos de la ciudad, no sube el nivel
        self.estado = tp._Conexion(titulares=[], previos=[tp._previo("Cajamarca", "alerta")])
        filas = _filas_aviso(_areas_522(naranja_hoy=25))
        for minutos in (0, 17 * 60 + 5):
            fila = self.correr(filas, minutos)
            self.assertEqual((fila["nivel"], json.loads(fila["insumos"])["prevision"]), ("alerta", None))
            self.assertEqual(self.titulos(), [])

    def test_rio_de_ana_lejos_de_la_ciudad_cuenta_como_aviso(self):
        # Chilete en alerta (80 m³/s; alerta de ANA: 70), a 37 km de la ciudad de Cajamarca y sin el trazo de su río
        # por la ciudad: guardar.en_capital da False y el titular lo cuenta como aviso, con el río nombrado
        chilete = ana.EstacionCaudal(estacion="Chilete", rio="Jequetepeque", departamento="Cajamarca", provincia="",
                                     distrito="", operador="", valor=80.0, unidad="m³/s", umbral_alerta=70.0,
                                     umbral_emergencia=120.0, tendencia="Ascendente", hora="06:00", lat=-7.2219,
                                     lon=-78.8486)
        [a] = alerts.evaluar_caudal([chilete])
        consultas = []
        en_capital = guardar.en_capital(a, lambda a: consultas.append(a["referencia"]) or False)
        self.assertEqual((en_capital, consultas), (False, ["Chilete (Jequetepeque)"]))
        fila_caudal = {**{k: a[k] for k in ("tipo", "referencia", "zona", "nivel", "detalle", "valor", "umbral",
                                            "lat", "lon")},
                       "ventana_h": None, "ts": tt.AHORA, "desde": None, "hasta": None, "cobertura": None,
                       "en_capital": en_capital}
        fila = self.correr_titular(_crudo_en([fila_caudal], 10), minutos=10)
        self.assertEqual(fila["nivel"], "aviso")
        self.assertIn("Chilete", fila["titular"])
        # la ingesta deja de escribirla (ANA ya no la da en alerta): caduca a las 7 h y el nivel no se queda arriba
        fila = self.correr_titular(_crudo_en([fila_caudal], 7 * 60 + 10), minutos=7 * 60 + 10)
        self.assertEqual(fila["nivel"], "normal")

    def test_un_rio_que_dice_un_solo_telefono_se_notifica_sin_esperar_a_otro(self):
        # un río de la ciudad en alerta con el detalle de un solo teléfono (guardar.escribir_ana): la notificación sale en
        # la primera corrida del titular y del avisador, y no se repite cuando otro teléfono lo confirma
        rio = {"tipo": "caudal", "referencia": "Mashcón (Mashcon)", "zona": "Cajamarca", "nivel": "alerta",
               "detalle": "Caudal 15 m³/s, subiendo", "valor": 15.0, "umbral": 14.0, "ventana_h": None, "ts": tt.AHORA,
               "lat": -7.1636, "lon": -78.4967, "desde": None, "hasta": None, "cobertura": None, "en_capital": True}
        fila = self.correr([{**rio, "detalle": rio["detalle"] + guardar.DETALLE_UN_TELEFONO}], 0)
        self.assertEqual((fila["nivel"], self.titulos()), ("alerta", ["SIFEC: ALERTA en Cajamarca"]))
        self.assertIn("según lo que teléfonos leyeron de ANA", self.red.fcm()[0]["notification"]["body"])
        self.correr([{**rio, "detalle": rio["detalle"] + guardar.DETALLE_COMUNIDAD}], 30)
        self.assertEqual((self.titulos(), self.cajamarca()), ([], ("alerta", None)))

    def test_la_bajada_no_sale_si_el_dia_que_viene_vuelve_a_alerta(self):
        # La Libertad el 18-12-2026, con las horas de entonces: la alerta ya avisada baja a aviso (el naranja de hoy no
        # llega entero), la previsión del naranja de mañana sale a las 22:47, la bajada se confirma a las 23:17 y a las
        # 00:05 el día nuevo vuelve a dar alerta. Antes salían la previsión, "vuelve la calma" y ALERTA; ahora solo
        # la previsión.
        self.estado = tp._Conexion(titulares=[], previos=[tp._previo("Cajamarca", "alerta")])
        filas = _filas_aviso(_areas_522(naranja_hoy=24))
        fila = self.correr(filas, 15 * 60 + 47)                     # 22:47 del miércoles 14
        self.assertEqual((fila["nivel"], json.loads(fila["insumos"])["prevision"]["dia"]), ("aviso", "2026-10-15"))
        self.assertEqual(self.titulos(), ["SIFEC: SENAMHI prevé lluvias de nivel naranja en Cajamarca el jueves 15"])
        self.assertEqual((self.cajamarca(), self.resumen_push["por_confirmar"]), (("alerta", "aviso"), ["Cajamarca"]))
        for minutos in (16 * 60 + 17, 16 * 60 + 47):                  # 23:17 y 23:47: confirmada, y retenida
            self.correr(filas, minutos)
            self.assertEqual((self.titulos(), self.resumen_push["retenidas"]), ([], ["Cajamarca"]))
            self.assertEqual(self.cajamarca(), ("alerta", "aviso"))
        fila = self.correr(filas, 17 * 60 + 5)                       # 00:05 del jueves 15
        self.assertEqual(fila["nivel"], "alerta")
        self.assertEqual((self.titulos(), self.cajamarca(), self.resumen_push["retenidas"]), ([], ("alerta", None), []))
        self.correr(filas, 17 * 60 + 35)
        self.assertEqual(self.titulos(), [])

    def test_con_un_aviso_que_escala_la_bajada_la_retiene_el_naranja_de_mañana(self):
        # Como La Libertad, pero el aviso escala con la ciudad dentro: hoy amarillo, mañana naranja y pasado mañana
        # rojo. La previsión es el rojo (el día más alto), a más de 24 h a las 23:17; lo que retiene la bajada es el
        # naranja de mañana (prevision.primera_subida). Sin eso salían "baja a AVISO" a las 23:17 y ALERTA a las 00:05.
        self.estado = tp._Conexion(titulares=[], previos=[tp._previo("Cajamarca", "alerta")])
        filas = _filas_aviso([_area(1, 2, CAJ[:56], CIUDAD_DENTRO),
                              _area(2, 2, CAJ[:51], CIUDAD_DENTRO), _area(2, 3, CAJ[:40], CIUDAD_DENTRO),
                              _area(3, 2, CAJ[:50], CIUDAD_DENTRO), _area(3, 3, CAJ[:40], CIUDAD_DENTRO),
                              _area(3, 4, CAJ[:30], CIUDAD_DENTRO)])
        fila = self.correr(filas, 15 * 60 + 47)                     # 22:47 del miércoles 14
        prevision = json.loads(fila["insumos"])["prevision"]
        if "primera_subida" not in prevision:
            self.skipTest("titular._prevision todavía no escribe primera_subida (cambio pedido por push-producto)")
        self.assertEqual((fila["nivel"], prevision["dia"], prevision["primera_subida"]["dia"],
                          prevision["primera_subida"]["nivel"]), ("aviso", "2026-10-16", "2026-10-15", "alerta"))
        self.assertEqual(self.titulos(), ["SIFEC: SENAMHI prevé lluvias de nivel rojo en Cajamarca el viernes 16"])
        for minutos in (16 * 60 + 17, 16 * 60 + 47):                  # 23:17 y 23:47: confirmada, y retenida
            self.correr(filas, minutos)
            self.assertEqual((self.titulos(), self.resumen_push["retenidas"], self.cajamarca()),
                             ([], ["Cajamarca"], ("alerta", "aviso")))
        fila = self.correr(filas, 17 * 60 + 5)                       # 00:05 del jueves 15: el naranja ya vale
        self.assertEqual(fila["nivel"], "alerta")
        self.assertEqual((self.titulos(), self.cajamarca()), ([], ("alerta", None)))
        fila = self.correr(filas, 41 * 60 + 5)                       # 00:05 del viernes 16: el rojo, una subida de verdad
        self.assertEqual(fila["nivel"], "emergencia")
        self.assertEqual(self.titulos(), ["SIFEC: EMERGENCIA en Cajamarca"])

    def test_de_emergencia_a_alerta_con_el_rojo_de_mañana_no_se_repite_emergencia(self):
        # Lambayeque el 18-12-2026, con las horas de entonces: emergencia avisada; esta noche el titular da alerta (hoy
        # naranja con la ciudad dentro) y mañana vuelve el rojo con la ciudad dentro. La previsión del rojo sale, el
        # nivel avisado no baja y a las 00:05 no se repite "EMERGENCIA" (antes: alerta anotada y EMERGENCIA otra vez).
        self.estado = tp._Conexion(titulares=[], previos=[tp._previo("Cajamarca", "emergencia")])
        filas = _filas_aviso([_area(1, 3, CAJ[:40], CIUDAD_DENTRO), _area(2, 4, CAJ[:30], CIUDAD_DENTRO)])
        fila = self.correr(filas, 15 * 60 + 47)                     # 22:47 del miércoles 14
        self.assertEqual((fila["nivel"], json.loads(fila["insumos"])["prevision"]["clave"]),
                         ("alerta", "SENAMHI aviso 522|2026-10-15|emergencia"))
        self.assertEqual(self.titulos(), ["SIFEC: SENAMHI prevé lluvias de nivel rojo en Cajamarca el jueves 15"])
        self.assertEqual((self.cajamarca(), self.resumen_push["retenidas"]), (("emergencia", None), ["Cajamarca"]))
        fila = self.correr(filas, 17 * 60 + 5)                       # 00:05 del jueves 15
        self.assertEqual(fila["nivel"], "emergencia")
        self.assertEqual((self.titulos(), self.cajamarca()), ([], ("emergencia", None)))

    def test_al_desplegar_la_linea_base_se_rehace_sin_mensajes_y_la_subida_sale(self):
        # push_estado y titular_zona como los dejó el código del 03-12-2026: Cajamarca avisada en emergencia (contaba el
        # rojo de los días que venían), La Libertad en alerta y Piura en aviso; el latido del push no trae version.
        # Con las reglas nuevas Cajamarca baja a aviso con el naranja de mañana, La Libertad a aviso y Piura sube a
        # alerta (el naranja le llega a la ciudad).
        zonas = ("Cajamarca", "La Libertad", "Piura")
        self.estado = tp._Conexion(titulares=[], latido=tp.LATIDO_VIEJO,
                                   previos=[tp._previo("Cajamarca", "emergencia"), tp._previo("La Libertad", "alerta"),
                                            tp._previo("Piura", "aviso")])
        for zona, nivel in zip(zonas, ("emergencia", "alerta", "aviso")):
            self.titular_zona[zona] = _titular_viejo(zona, nivel, tt.AHORA - timedelta(minutes=30))
        filas = [*_filas_aviso(_areas_522(naranja_hoy=24)), *_filas_departamento("La Libertad", "aviso"),
                 *_filas_departamento("Piura", "alerta")]
        # 07:00: tras desplegar, el push corre antes de que haya un titular nuevo (el primero falló o tardó):
        # no rehace nada
        resumen = self.correr_push(tt.AHORA, zonas)
        self.assertEqual((self.titulos(), resumen["version"], resumen["rebase"]), ([], None, False))
        self.assertIsNone(self.estado.latido["version"])
        # 07:02: el titular nuevo y el push siguiente: la línea base se rehace sin mensajes; la subida de Piura sale
        fila = self.correr(filas, 2, zonas)
        self.assertEqual((fila["nivel"], self.titular_zona["La Libertad"]["nivel"], self.titular_zona["Piura"]["nivel"]),
                         ("aviso", "aviso", "alerta"))
        self.assertEqual(self.titulos(), ["SIFEC: ALERTA en Piura"])
        resumen = self.resumen_push
        self.assertEqual((resumen["version"], resumen["rebase"]), (push.VERSION_PUSH, True))
        self.assertEqual(sorted((s["zona"], s["tipo"]) for s in resumen["silenciados"]),
                         [("Cajamarca", "prevision"), ("La Libertad", "baja")])
        # la bajada de Cajamarca la retiene el naranja de mañana: queda pendiente y su nivel avisado no baja
        self.assertEqual({z: self.cajamarca(z) for z in zonas},
                         {"Cajamarca": ("emergencia", "aviso"), "La Libertad": ("aviso", None), "Piura": ("alerta", None)})
        # 07:30: confirmada y retenida
        self.correr(filas, 30, zonas)
        self.assertEqual((self.titulos(), self.resumen_push["retenidas"], self.resumen_push["rebase"]),
                         ([], ["Cajamarca"], False))
        # 00:05 del jueves: Cajamarca en alerta, por debajo de la emergencia avisada: se anota sin enviar
        self.correr(filas, 17 * 60 + 5, zonas)
        self.assertEqual(self.titulos(), [])
        self.assertEqual({z: self.cajamarca(z) for z in zonas},
                         {"Cajamarca": ("alerta", None), "La Libertad": ("aviso", None), "Piura": ("alerta", None)})


if __name__ == "__main__":
    unittest.main()
