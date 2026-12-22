"""
Avisos hidrológicos de SENAMHI (backend/connectors/senamhi_avisos_hidro.py): la lista (vigentes +
historial de 12 meses), el detalle de un aviso y las descargas simuladas, sobre la API del observatorio.
Sin red: solo librería estándar.

Muestras reales (backend/tests/muestras/, respuestas de https://servicios.senamhi.gob.pe/api/ del
18-12-2026; los historiales recortados para que pesen poco, el resto tal cual):
  senamhi_api_hidro_vigentes_20261218.json         los 2 avisos en curso: 1935 del Pachitea (Puerto
                                                    Inca, 231101) y 1924 del Ucayali (Requena, 250101)
  senamhi_api_hidro_historial_2026_20261218.json   226 de los 1931 finalizados de 2026: los 24 del
                                                    Mashcón, los 150 más nuevos, los de las muestras
                                                    HTML viejas (1169 rojo del Mashcón, 1624 del Napo,
                                                    1649 de Enapu Perú, los 7 vigentes del 03-10), los
                                                    "Sin nivel", títulos con erratas y estaciones que
                                                    cambiaron de código
  senamhi_api_hidro_historial_2025_20261218.json   33 de los 2033 de 2025: los que terminaron en
                                                    diciembre de 2025 o en enero de 2026 y 10 del Mashcón
  senamhi_api_hidro_detalle_<id>_<lugar>_20261218.json  detalles: 67552 (Mashcón, rojo, m3/s), 70483 (Napo,
                                                    descenso, m.s.n.m), 70615 (Amazonas en Enapu Perú:
                                                    "SITUACIÓN ACTUAL", leyenda de vaciante), 71148
                                                    (Requena, plazo extendido) y 71162 (Pachitea, en m)
  senamhi_api_hidro_detalle_404_20261218.json      lo que responde un detalle con otro código de estación
"""
import copy
import io
import json
import logging
import unittest
import urllib.error
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
from unittest import mock

from backend.connectors import _http
from backend.connectors import senamhi_avisos_hidro as sh
from backend.connectors.senamhi import HORA_PERU

MUESTRAS = Path(__file__).parent / "muestras"
HOY = date(2026, 12, 18)


def _crudo(nombre: str) -> bytes:
    return (MUESTRAS / nombre).read_bytes()


def _data(nombre: str, tipo: type = list):
    return sh.leer(_crudo(nombre), nombre, tipo)


VIGENTES = _data("senamhi_api_hidro_vigentes_20261218.json")
H2026 = _data("senamhi_api_hidro_historial_2026_20261218.json")
H2025 = _data("senamhi_api_hidro_historial_2025_20261218.json")
MASHCON_ROJO = _data("senamhi_api_hidro_detalle_67552_mashcon_20261218.json", dict)
NAPO_DESCENSO = _data("senamhi_api_hidro_detalle_70483_napo_20261218.json", dict)
ENAPU_SITUACION = _data("senamhi_api_hidro_detalle_70615_enapu_20261218.json", dict)
REQUENA = _data("senamhi_api_hidro_detalle_71148_requena_20261218.json", dict)
PACHITEA = _data("senamhi_api_hidro_detalle_71162_pachitea_20261218.json", dict)
NO_EXISTE = _crudo("senamhi_api_hidro_detalle_404_20261218.json")
VACIO = dict.fromkeys(sh.CLAVES_DETALLE)


def _lista(vigentes=VIGENTES, actual=H2026, anterior=H2025) -> sh.Lista:
    return sh.Lista(vigentes=list(vigentes), historial={2026: list(actual), 2025: list(anterior)})


def _uno(ca: int) -> dict:
    """Copia de un aviso real del historial de 2026 (para variarlo)."""
    return copy.deepcopy(next(x for x in H2026 if x["id"] == ca))


def _detalle(base: dict, **cambios) -> dict:
    """Copia de un detalle real con campos de hydrologicalWarning cambiados (None: se quita el campo)."""
    d = copy.deepcopy(base)
    for k, v in cambios.items():
        if v is None:
            d["hydrologicalWarning"].pop(k, None)
        else:
            d["hydrologicalWarning"][k] = v
    return d


class TestRespuesta(unittest.TestCase):
    """El sobre de la API: {status, message, data}. Si cambia, un ValueError que dice qué y dónde."""

    def test_muestras_reales(self):
        self.assertEqual((len(VIGENTES), len(H2026), len(H2025)), (2, 226, 33))
        self.assertEqual(set(MASHCON_ROJO), {"legends", "hydrologicalWarning"})

    def test_status_false_con_el_motivo_de_senamhi(self):
        with self.assertRaises(ValueError) as e:
            sh.leer(NO_EXISTE, "detalle", dict)
        self.assertIn("status False a detalle: No existe un aviso hidrológico con el código 71,162 para esa estación",
                      str(e.exception))

    def test_data_de_otro_tipo(self):
        for data in (None, {"avisos": []}, "x"):
            with self.assertRaises(ValueError) as e:
                sh.leer(json.dumps({"status": True, "message": "ok", "data": data}), "lista", list)
            self.assertIn("trae data de tipo", str(e.exception))
        with self.assertRaises(ValueError):
            sh.leer(json.dumps({"status": True, "data": []}), "detalle", dict)

    def test_no_es_json_o_no_es_la_api(self):
        for texto, mensaje in (("<html><body>Mantenimiento</body></html>", "no es JSON"),
                               ('{"status": true', "no es JSON"),
                               ("[]", "no tiene la forma"),
                               ('{"data": []}', "no tiene la forma"),
                               ('{"status": "true", "data": []}', "status 'true'")):
            with self.assertRaises(ValueError) as e:
                sh.leer(texto, "lista", list)
            self.assertIn(mensaje, str(e.exception), texto)


class TestLista(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.filas = sh.parsear_lista(_lista(), HOY)
        cls.por_ca = {f.ca: f for f in cls.filas}

    def test_conteos_de_la_muestra(self):
        f = self.filas
        # 226 de 2026, 11 de 2025 que terminaron desde el 18-12-2025 y los 2 vigentes
        self.assertEqual(len(f), 239)
        self.assertEqual(sorted(x.ca for x in f if x.vigente), [71148, 71162])
        self.assertEqual(sum(x.ce == "220213" for x in f), 24)      # Mashcón
        self.assertEqual({k: sum(x.sentido == k for x in f) for k in sh.SENTIDOS},
                         {"crecida": 122, "descenso": 10, "indeterminado": 107})
        self.assertEqual({k: sum(x.nivel == k for x in f) for k in (2, 3, 4, None)}, {2: 135, 3: 78, 4: 24, None: 2})
        self.assertFalse(any(x.ambiguo for x in f))
        self.assertEqual([x.ca for x in f], sorted((x.ca for x in f), reverse=True))   # los más nuevos primero

    def test_fila_del_mashcon(self):
        f = self.por_ca[67739]
        self.assertEqual((f.ce, f.numero, f.nivel, f.sentido, f.vigente), ("220213", 1233, 2, "crecida", False))
        self.assertEqual((f.inicio_dia, f.fin_dia, f.duracion_h), (date(2026, 3, 17), date(2026, 3, 18), 24))
        self.assertEqual(f.titulo, "INCREMENTO DEL CAUDAL DEL RÍO MASHCÓN - ESTACIÓN MASHCÓN")   # UTF-8
        self.assertEqual(f.url, "https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/avisos-hidrologicos/"
                                "67739?stationCode=220213")

    def test_rojo_descenso_y_situacion_actual(self):
        rojo = self.por_ca[67552]            # el mismo ca y N.º que en la web vieja
        self.assertEqual((rojo.numero, rojo.nivel, rojo.vigente, rojo.duracion_h), (1169, 4, False, 10))
        napo = self.por_ca[70483]
        # SENAMHI lo acortó después del 03-10: la web vieja decía fin el 04-10 y 60 h
        self.assertEqual((napo.ce, napo.numero, napo.vigente, napo.sentido, napo.nivel, napo.duracion_h, napo.fin_dia),
                         ("240111", 1624, False, "descenso", 2, 27, date(2026, 10, 3)))
        # "SITUACIÓN ACTUAL DEL ..." no dice si el río sube o baja: lo decide el detalle
        self.assertEqual(rojo.sentido, "indeterminado")
        self.assertEqual(self.por_ca[70487].sentido, "indeterminado")

    def test_vigentes(self):
        f = self.por_ca[71162]
        self.assertEqual((f.ce, f.numero, f.nivel, f.sentido, f.vigente, f.ambiguo), ("231101", 1935, 2, "crecida", True, False))
        self.assertEqual((f.inicio_dia, f.fin_dia, f.duracion_h), (date(2026, 12, 18), date(2026, 12, 19), 32))
        self.assertEqual(f.titulo, "INCREMENTO DEL NIVEL DEL RÍO PACHITEA - ESTACIÓN PUERTO INCA")
        r = self.por_ca[71148]                # plazo extendido: casi una semana
        self.assertEqual((r.ce, r.numero, r.vigente, r.duracion_h), ("250101", 1924, True, 155))

    def test_codigos_de_estacion(self):
        self.assertEqual(self.por_ca[71161].ce, "472A571A")          # con letras (Huallape)
        # Taruca era '472B730C' en la web vieja y la API la publica como '230002': se guarda con el viejo (con él
        # se armaron rio_cauce y rio_vigilado) y la url y el detalle usan el de la API; su aviso de febrero no
        # trae nivel
        taruca = self.por_ca[65908]
        self.assertEqual((taruca.ce, taruca.ce_api, taruca.nivel, taruca.numero), ("472B730C", "230002", None, 290))
        self.assertTrue(taruca.url.endswith("/avisos-hidrologicos/65908?stationCode=230002"), taruca.url)
        enapu = self.por_ca[70615]                                                 # Enapu Perú (río Amazonas)
        self.assertEqual((enapu.ce, enapu.ce_api), ("240102", "47252718"))
        self.assertNotIn("220213", sh.CODIGOS_CAMBIADOS)                          # el Mashcón no cambió
        self.assertEqual((self.por_ca[67739].ce, self.por_ca[67739].ce_api), ("220213", "220213"))
        # ninguna fila de la muestra se guarda con un código nuevo; cada nuevo vuelve a un solo viejo
        self.assertFalse({f.ce for f in self.filas} & set(sh.CODIGOS_CAMBIADOS.values()))
        self.assertEqual(sh.CODIGO_GUARDADO, {n: v for v, n in sh.CODIGOS_CAMBIADOS.items()})
        self.assertEqual(len(sh.CODIGO_GUARDADO), len(sh.CODIGOS_CAMBIADOS))
        self.assertFalse(set(sh.CODIGOS_CAMBIADOS) & set(sh.CODIGO_GUARDADO))     # ninguno es viejo y nuevo a la vez

    def test_titulos_como_en_la_web_vieja(self):
        # la API escribe 'SITUACiÓN' y dobles espacios; la web vieja los mostraba en mayúsculas y simples
        self.assertEqual(self.por_ca[66160].titulo, "SITUACIÓN ACTUAL DEL CAUDAL DEL RÍO CHICAMA - ESTACIÓN SALINAR")
        self.assertEqual(self.por_ca[67572].titulo, "SITUACIÓN ACTUAL DEL CAUDAL DEL RÍO CHILLÓN - ESTACIÓN PARIACANCHA")

    def test_ventana_de_12_meses(self):
        # el 18-12-2026 entran los de 2025 que terminaron desde el 18-12-2025 (65259 justo ese día)
        de_2025 = sorted(f.ca for f in self.filas if f.inicio_dia.year == 2025)
        self.assertEqual(len(de_2025), 11)
        self.assertIn(65259, de_2025)
        self.assertNotIn(65259, {f.ca for f in sh.parsear_lista(_lista(), HOY + timedelta(days=1))})
        # los que cruzaron el año están en el historial de 2025 con su fin de enero
        cruza = self.por_ca[65396]
        self.assertEqual((cruza.numero, cruza.inicio_dia, cruza.fin_dia), (2035, date(2025, 12, 31), date(2026, 1, 3)))
        # los vigentes entran siempre
        self.assertTrue({71162, 71148} <= {f.ca for f in sh.parsear_lista(_lista(), date(2028, 1, 1))})

    def test_lista_vacia(self):
        self.assertEqual(sh.parsear_lista(sh.Lista(vigentes=[], historial={}), HOY), [])
        self.assertEqual(sh.parsear_lista(sh.Lista(vigentes=[], historial={2026: [], 2025: []}), HOY), [])

    def test_avisos_raros_se_saltan(self):
        base = _uno(71161)

        def con(**cambios):
            x = copy.deepcopy(base)
            for k, v in cambios.items():
                if v is None:
                    x.pop(k)
                else:
                    x[k] = v
            return x
        raros = [con(id=None), con(id=0), con(id=True), con(number=None), con(stationCode=None),
                 con(stationCode="22 02"), con(stationCode="220213&x=1"), con(title="  "),
                 con(startDate="2026-12-17"), con(endDate=None), "no es un aviso", None]
        buenos = [con(id=1, number="12"),                                       # N.º como texto
                  con(id=2, level={"code": 0, "name": "Sin nivel"}),
                  con(id=3, level={"name": "Fuerte"}),                         # sin código: por el nombre
                  con(id=4, level={"code": "4", "name": "Extrema"}),
                  con(id=5, level=None),
                  con(id=6, endDate="16/12/2026 23:00 horas"),                  # fin antes del inicio
                  con(id=7, title="INCREMENTO  DEL CAUDAL\n DEL RÍO MASHCÓN")]
        with self.assertLogs(sh.log, logging.WARNING) as registro:
            f = {x.ca: x for x in sh.parsear_lista(sh.Lista(vigentes=[], historial={2026: raros + buenos}), HOY)}
        self.assertIn("0 de la lista de vigentes (-) y 12 del historial", registro.output[0])
        self.assertEqual(sorted(f), [1, 2, 3, 4, 5, 6, 7])
        self.assertEqual(f[1].numero, 12)
        self.assertEqual([f[i].nivel for i in (2, 3, 4, 5)], [None, 3, 4, None])
        self.assertIsNone(f[6].duracion_h)
        self.assertEqual((f[7].titulo, f[7].sentido), ("INCREMENTO DEL CAUDAL DEL RÍO MASHCÓN", "crecida"))

    def test_avisos_ilegibles_por_pedido(self):
        """leer_lista: los de la lista de vigentes, uno por uno (pueden estar en curso); los del historial, contados."""
        bueno = dict(_uno(71161), id=1, status="Vigente")
        sin_fechas = dict(_uno(71161), id=2, status="Vigente", startDate="2026-12-17T09:00:00-05:00", endDate=None)
        sin_id = {k: v for k, v in dict(_uno(71161), status="Vigente").items() if k != "id"}
        lista = sh.Lista(vigentes=[bueno, sin_fechas, sin_id, None], historial={2026: H2026 + [{"id": 5}, "x"], 2025: H2025})
        with self.assertLogs(sh.log, logging.WARNING) as registro:
            leida = sh.leer_lista(lista, HOY)
        self.assertEqual(leida.vigentes_ilegibles, ["id 2: sin startDate, endDate legibles",
                                                    "el 3.º de la lista: sin id legible",
                                                    "el 4.º de la lista: no es un objeto"])
        self.assertEqual(leida.historial_ilegibles, 2)
        self.assertIn("3 de la lista de vigentes (id 2: sin startDate, endDate legibles; el 3.º de la lista: sin id "
                      "legible; el 4.º de la lista: no es un objeto) y 2 del historial", registro.output[0])
        self.assertEqual([f.ca for f in leida.filas if f.vigente], [1])
        self.assertEqual(len(leida.filas), 237 + 1)                     # los legibles de la muestra y el vigente
        # con la muestra tal cual no se salta nada, y parsear_lista da las mismas filas
        leida = sh.leer_lista(_lista(), HOY)
        self.assertEqual((leida.vigentes_ilegibles, leida.historial_ilegibles), ([], 0))
        self.assertEqual(leida.filas, self.filas)

    def test_id_repetido(self):
        a, b = _uno(71161), _uno(71161)
        b["number"] = 99
        [f] = sh.parsear_lista(sh.Lista(vigentes=[], historial={2026: [a, b]}), HOY)
        self.assertEqual(f.numero, 99)
        # en las dos listas: los datos son los de la lista de vigentes
        c = dict(_uno(71161), status="Vigente", number=100)
        [f] = sh.parsear_lista(sh.Lista(vigentes=[c], historial={2026: [a]}), HOY)
        self.assertEqual(f.numero, 100)

    def test_vigencia_con_dos_senales(self):
        """Estar en la lista de vigentes y el status: si no coinciden, vigente y ambiguo; cancelado, nunca."""
        def fila(vigentes=None, historial=None):
            def aviso(estado):
                x = _uno(71161)
                if estado == "cancelled":
                    x.update(status="Vigente", cancelled=True)
                else:
                    x["status"] = estado
                return x
            lista = sh.Lista(vigentes=[aviso(vigentes)] if vigentes else [],
                             historial={2026: [aviso(historial)] if historial else []})
            [f] = sh.parsear_lista(lista, HOY)
            return f.vigente, f.ambiguo
        self.assertEqual(fila(vigentes="Vigente"), (True, False))                 # como hoy
        self.assertEqual(fila(vigentes="Emitido"), (True, False))
        self.assertEqual(fila(vigentes=" VIGENTE "), (True, False))
        self.assertEqual(fila(historial="Finalizado"), (False, False))            # como hoy
        self.assertEqual(fila(vigentes="Finalizado"), (True, True))               # en curso pero "Finalizado"
        self.assertEqual(fila(vigentes="En evaluación"), (True, True))            # status desconocido
        self.assertEqual(fila(historial="Vigente"), (True, True))                 # el historial dice vigente
        self.assertEqual(fila(vigentes="Vigente", historial="Finalizado"), (True, True))   # en las dos listas
        self.assertEqual(fila(vigentes="Vigente", historial="Vigente"), (True, False))
        self.assertEqual(fila(vigentes="Cancelado"), (False, False))
        self.assertEqual(fila(vigentes="cancelled"), (False, False))
        self.assertEqual(fila(vigentes="Vigente", historial="Anulado"), (False, False))
        self.assertEqual(fila(historial="Sin status"), (False, False))

    def test_sentido_del_titulo(self):
        casos = {
            "INCREMENTO DEL CAUDAL DEL RÍO MASHCÓN - ESTACIÓN MASHCÓN": "crecida",
            "INCREMENTO DEL NIVEL DEL RÍO AMAZONAS": "crecida",
            "INCREMENTO ACTUAL DEL NIVEL DEL RÍO HUALLAGA": "crecida",
            "CRECIDA DEL RÍO PIURA": "crecida",
            "DESCENSO DEL NIVEL DEL RÍO NAPO - ESTACIÓN BELLAVISTA": "descenso",
            "SITUACIÓN ACTUAL DEL DESCENSO DEL NIVEL DEL RÍO UCAYALI": "descenso",
            "SITUACIÓN ACTUAL DEL NIVEL DEL RÍO AMAZONAS - ESTACIÓN ENAPU PERÚ": "indeterminado",
            "SITUACION ACTUAL DEL CAUDAL DEL RÍO ALAMOR": "indeterminado",   # en la costa puede ser crecida
            "SITUCION ACTUAL DEL NIVEL DEL RÍO NANAY": "indeterminado",      # con la errata de SENAMHI
            "SITUACiÓN ACTUAL DEL CAUDAL DEL RÍO CHICAMA": "indeterminado",
            "": "indeterminado",
        }
        for titulo, sentido in casos.items():
            self.assertEqual(sh.sentido_del_titulo(titulo), sentido, titulo)

    def test_sentido_del_aviso(self):
        # la regla de la BD (trigger aviso_hidrologico_sentido): título explícito, si no la leyenda roja, si no
        # "ACTUAL DEL CAUDAL" es crecida; "... DEL NIVEL ..." sin leyenda clara sigue indeterminado
        desborde, vaciante = "Probable desborde del río.", "Indica mayor descenso en el nivel del río y encallamiento."
        casos = (
            ("INCREMENTO DEL CAUDAL DEL RÍO MASHCÓN - ESTACIÓN MASHCÓN", None, "crecida"),
            ("INCREMENTO DEL NIVEL DEL RÍO NAPO", vaciante, "crecida"),                   # manda el título
            ("DESCENSO DEL NIVEL DEL RÍO NAPO - ESTACIÓN BELLAVISTA", desborde, "descenso"),
            ("SITUACIÓN ACTUAL DEL NIVEL DEL RÍO AMAZONAS - ESTACIÓN ENAPU PERÚ", vaciante, "descenso"),
            ("SITUACIÓN ACTUAL DEL NIVEL DEL RÍO AMAZONAS - ESTACIÓN ENAPU PERÚ", desborde, "crecida"),
            ("SITUACIÓN ACTUAL DEL NIVEL DEL RÍO AMAZONAS - ESTACIÓN ENAPU PERÚ", None, "indeterminado"),
            ("SITUACIÓN ACTUAL DEL NIVEL DEL RÍO AMAZONAS", "Desborde por descenso.", "indeterminado"),
            ("SITUACION ACTUAL DEL CAUDAL DEL RÍO ALAMOR", None, "crecida"),
            ("SITUACiÓN ACTUAL DEL CAUDAL DEL RÍO CHICAMA", "Condiciones normales.", "crecida"),
            ("SITUACIÓN ACTUAL DEL CAUDAL DEL RÍO CHICAMA", "Condiciones de estiaje severo.", "descenso"),
            ("SITUACIÓN ACTUAL DEL CAUDAL DEL RÍO CHICAMA", "Desborde por descenso.", "crecida"),
            ("", None, "indeterminado"),
        )
        for titulo, leyenda, sentido in casos:
            self.assertEqual(sh.sentido_del_aviso(titulo, leyenda), sentido, (titulo, leyenda))
        # en la muestra (sin detalles): los 49 "SITUACIÓN ACTUAL DEL CAUDAL ..." pasan a crecida
        filas = sh.parsear_lista(_lista(), HOY)
        self.assertEqual({k: sum(sh.sentido_del_aviso(x.titulo) == k for x in filas) for k in sh.SENTIDOS},
                         {"crecida": 171, "descenso": 10, "indeterminado": 58})

    def test_sentido_del_aviso_es_la_regla_de_la_bd(self):
        # la última migración que define la función SQL: mismas palabras y en el mismo orden que sentido_del_aviso
        migraciones = sorted(Path(__file__).resolve().parents[2].glob("supabase/migrations/*.sql"))
        con_funcion = [m for m in migraciones
                       if "function public.aviso_hidrologico_sentido(" in m.read_text(encoding="utf-8")]
        self.assertTrue(con_funcion)
        sql = con_funcion[-1].read_text(encoding="utf-8").split("function public.aviso_hidrologico_sentido(", 1)[1]
        sql = sql.split("$$;", 1)[0]
        orden = ["like '%DESCENSO%' then 'descenso'", "like '%INCREMENTO%'", "like '%CRECIDA%' then 'crecida'",
                 f"~* '({sh._LEYENDA_DESCENSO.pattern})'", f"!~* '({sh._LEYENDA_CRECIDA.pattern})' then 'descenso'",
                 f"~* '({sh._LEYENDA_CRECIDA.pattern})'", f"!~* '({sh._LEYENDA_DESCENSO.pattern})' then 'crecida'",
                 "like '%ACTUAL DEL CAUDAL%' then 'crecida'", "else 'indeterminado'"]
        posiciones = [sql.find(x) for x in orden]
        self.assertNotIn(-1, posiciones, dict(zip(orden, posiciones)))
        self.assertEqual(posiciones, sorted(posiciones))

    def test_punto_y_nombres_para_la_alerta(self):
        f = self.por_ca[71162]
        self.assertEqual((f.departamento, f.rio, f.estacion, f.lat, f.lon),
                         ("HUANUCO", "PACHITEA", "PUERTO INCA", -9.384, -74.968))
        self.assertEqual((f.inicio, f.fin, f.emision), (datetime(2026, 12, 18, 6, 0, tzinfo=HORA_PERU),
                                                        datetime(2026, 12, 19, 14, 0, tzinfo=HORA_PERU),
                                                        datetime(2026, 12, 18, 7, 58, tzinfo=HORA_PERU)))
        r = self.por_ca[71148]
        self.assertEqual((r.departamento, r.rio, r.estacion, r.lat, r.lon), ("LORETO", "UCAYALI", "REQUENA", -5.041, -73.84))
        # el historial trae latitude y longitude en null
        m = self.por_ca[67739]
        self.assertEqual((m.departamento, m.rio, m.estacion, m.lat, m.lon), ("CAJAMARCA", "MASHCÓN", "MASHCÓN", None, None))
        self.assertEqual(m.emision, datetime(2026, 3, 17, 6, 26, tzinfo=HORA_PERU))
        self.assertEqual(sum(x.lat is not None for x in self.filas), 2)
        # coordenadas raras: texto, fuera del Perú, booleanos o solo una de las dos
        casos = ((("-9.384", "-74.968"), (-9.384, -74.968)), ((5.2, -74.9), (None, None)), ((-9.3, 74.9), (None, None)),
                 ((True, -74.9), (None, None)), (("", -74.9), (None, None)), ((float("nan"), -74.9), (None, None)),
                 ((-9.3, None), (None, None)))
        for (lat, lon), esperado in casos:
            item = dict(next(x for x in VIGENTES if x["id"] == 71162), latitude=lat, longitude=lon)
            [g] = sh.parsear_lista(_lista(vigentes=[item], actual=[], anterior=[]), HOY)
            self.assertEqual((g.lat, g.lon), esperado, (lat, lon))
            self.assertEqual(g.departamento, "HUANUCO")


class TestDetalle(unittest.TestCase):
    def test_mashcon_rojo(self):
        d = sh.parsear_detalle(MASHCON_ROJO)
        self.assertEqual((d["numero"], d["nivel"]), (1169, 4))
        self.assertEqual((d["valor"], d["unidad"], d["umbral_rojo"]), (30.17, "m3/s", 18.0))
        self.assertTrue(d["areas"].startswith("Las potenciales áreas de afectación"))
        self.assertIn("BAMBAMARCA CHICO", d["areas"])
        self.assertTrue(d["areas"].endswith("MOLLEPAMPA."))
        self.assertTrue(d["significado_rojo"].startswith("Se espera desborde del río"))
        self.assertEqual((d["sentido"], d["tendencia"]), ("crecida", "crecida"))
        self.assertEqual(d["inicio"], datetime(2026, 3, 13, 6, 0, tzinfo=HORA_PERU))
        self.assertEqual(d["fin"], datetime(2026, 3, 13, 16, 0, tzinfo=HORA_PERU))
        self.assertEqual(d["emision"], datetime(2026, 3, 13, 9, 36, tzinfo=HORA_PERU))
        self.assertEqual(d["inicio"].utcoffset(), timedelta(hours=-5))
        self.assertEqual(d["inicio"].isoformat(), "2026-03-13T06:00:00-05:00")
        self.assertEqual(set(d), set(sh.CLAVES_DETALLE))

    def test_napo_en_msnm(self):
        d = sh.parsear_detalle(NAPO_DESCENSO)
        self.assertEqual((d["numero"], d["nivel"]), (1624, 2))
        self.assertEqual((d["valor"], d["unidad"], d["umbral_rojo"]), (87.0, "m.s.n.m", 85.81))
        self.assertEqual((d["inicio"], d["fin"]), (datetime(2026, 10, 2, 6, 0, tzinfo=HORA_PERU),
                                                   datetime(2026, 10, 3, 9, 0, tzinfo=HORA_PERU)))
        # la leyenda del rojo de un aviso de descenso no habla de desborde
        self.assertNotIn("desborde", d["significado_rojo"])
        self.assertIn("encallamiento", d["significado_rojo"])
        self.assertEqual((d["sentido"], d["tendencia"]), ("descenso", "descenso"))

    def test_situacion_actual_es_vaciante_por_la_leyenda(self):
        # el título "SITUACIÓN ACTUAL DEL NIVEL DEL RÍO AMAZONAS - ESTACIÓN ENAPU PERÚ" no dice el sentido;
        # la leyenda del rojo habla de "mayor descenso en el nivel del río" y "encallamiento", y ascending es false
        d = sh.parsear_detalle(ENAPU_SITUACION)
        self.assertEqual((d["numero"], d["nivel"]), (1649, 3))
        self.assertEqual((d["valor"], d["unidad"], d["umbral_rojo"]), (108.66, "m.s.n.m", 107.96))
        self.assertEqual((d["inicio"], d["fin"]), (datetime(2026, 10, 13, 6, 0, tzinfo=HORA_PERU),
                                                   datetime(2026, 10, 20, 12, 0, tzinfo=HORA_PERU)))
        self.assertEqual(d["emision"], datetime(2026, 10, 13, 8, 29, tzinfo=HORA_PERU))
        self.assertIn("IQUITOS", d["areas"])
        self.assertTrue(d["areas"].endswith("FLOR DE AGOSTO."))
        self.assertIn("mayor descenso en el nivel", d["significado_rojo"])
        self.assertEqual((d["sentido"], d["tendencia"]), ("descenso", "descenso"))

    def test_vigentes_y_las_leyendas_de_crecida(self):
        # nivel en m (Pachitea) y las tres redacciones de la leyenda roja de una crecida
        p = sh.parsear_detalle(PACHITEA)
        self.assertEqual((p["numero"], p["valor"], p["unidad"], p["umbral_rojo"]), (1935, 7.44, "m", 9.6))
        self.assertEqual(p["fin"], datetime(2026, 12, 19, 14, 0, tzinfo=HORA_PERU))
        r = sh.parsear_detalle(REQUENA)
        self.assertEqual((r["numero"], r["valor"], r["umbral_rojo"]), (1924, 128.16, 129.22))
        for d, inicio in ((sh.parsear_detalle(MASHCON_ROJO), "Se espera desborde"),     # muy corto plazo
                          (p, "Probable desborde"),                                        # corto plazo
                          (r, "Previsión de desborde")):                                   # plazo extendido
            self.assertTrue(d["significado_rojo"].startswith(inicio), d["significado_rojo"])
            self.assertEqual((d["sentido"], d["tendencia"]), ("crecida", "crecida"))

    def test_sentido_del_detalle(self):
        self.assertEqual(sh.sentido_del_detalle("Se espera desborde del río. Probable inundación en zonas bajas."), "crecida")
        self.assertEqual(sh.sentido_del_detalle("Indica ... mayor descenso en el nivel del río ... encallamiento"), "descenso")
        self.assertEqual(sh.sentido_del_detalle("Condiciones de estiaje severo."), "descenso")
        # sin pistas, o con pistas de los dos lados, no se afirma nada
        self.assertIsNone(sh.sentido_del_detalle("Indica condiciones del río con tendencia ascendente en su nivel."))
        self.assertIsNone(sh.sentido_del_detalle("Desborde por descenso."))
        self.assertIsNone(sh.sentido_del_detalle(None))
        self.assertIsNone(sh.sentido_del_detalle(""))

    def test_sentido_de_la_tendencia(self):
        self.assertEqual(sh.sentido_de_la_tendencia(True, "Ascendente"), "crecida")
        self.assertEqual(sh.sentido_de_la_tendencia(False, "Descendente"), "descenso")
        self.assertEqual(sh.sentido_de_la_tendencia(None, "Ascendente"), "crecida")      # sin el booleano
        self.assertEqual(sh.sentido_de_la_tendencia(False, None), "descenso")
        self.assertIsNone(sh.sentido_de_la_tendencia(True, "Descendente"))                # se contradicen
        self.assertIsNone(sh.sentido_de_la_tendencia("true", None))                        # no es un booleano
        self.assertIsNone(sh.sentido_de_la_tendencia(None, "Estacionario"))
        self.assertIsNone(sh.sentido_de_la_tendencia(None, None))

    def test_respuesta_sin_aviso(self):
        self.assertEqual(sh.parsear_detalle({}), VACIO)
        self.assertEqual(sh.parsear_detalle(None), VACIO)
        self.assertEqual(sh.parsear_detalle(VIGENTES), VACIO)          # la lista no se confunde con un detalle
        self.assertEqual(sh.parsear_detalle({"legends": MASHCON_ROJO["legends"]}), VACIO)
        self.assertEqual(sh.parsear_detalle({"hydrologicalWarning": "x", "legends": []}), VACIO)

    def test_fechas(self):
        self.assertEqual(sh._fecha("Martes, 1 de Setiembre de 2026 a las 7:05 hrs"),
                         datetime(2026, 9, 1, 7, 5, tzinfo=HORA_PERU))
        self.assertEqual(sh._fecha("18/12/2026 06:00 horas"), datetime(2026, 12, 18, 6, 0, tzinfo=HORA_PERU))
        self.assertEqual(sh._fecha("viernes, 18 de diciembre de 2026 a las 06:00 horas"),
                         datetime(2026, 12, 18, 6, 0, tzinfo=HORA_PERU))
        self.assertEqual(sh._fecha("18/12/2026 4:00 p.m."), datetime(2026, 12, 18, 16, 0, tzinfo=HORA_PERU))
        self.assertIsNone(sh._fecha("31 de Junio de 2026 - 06:00"))          # no existe
        self.assertIsNone(sh._fecha("31/06/2026 06:00 horas"))
        self.assertIsNone(sh._fecha("13 de Marzzo de 2026 - 06:00"))
        self.assertIsNone(sh._fecha("18/12/2026"))                           # sin hora
        self.assertIsNone(sh._fecha("18/12/2026 16:00 p.m."))                # imposible
        self.assertIsNone(sh._fecha(None))
        self.assertIsNone(sh._fecha(1766055600))

    def test_variantes_de_la_api(self):
        """Cambios plausibles de la respuesta: o el dato correcto, o None; nunca uno equivocado."""
        def con(**cambios):
            return sh.parsear_detalle(_detalle(MASHCON_ROJO, **cambios))
        # coma decimal y números JSON
        self.assertEqual(con(lastHourValue="30,17")["valor"], 30.17)
        self.assertEqual(con(redThreshold="18,5")["umbral_rojo"], 18.5)
        self.assertEqual(con(lastHourValue=30.17, redThreshold=18)["valor"], 30.17)
        self.assertIsNone(con(lastHourValue="S/D")["valor"])
        self.assertIsNone(con(redThreshold=None)["umbral_rojo"])
        # a. m. / p. m.
        fin = "viernes, 13 de marzo de 2026 a las {} horas"
        self.assertEqual(con(endDate=fin.format("4:00 p.m."))["fin"], datetime(2026, 3, 13, 16, 0, tzinfo=HORA_PERU))
        self.assertIsNone(con(endDate=fin.format("16:00 p.m."))["fin"])
        # una fecha sin hora no se completa con nada
        d = con(startDate="viernes, 13 de marzo de 2026")
        self.assertIsNone(d["inicio"])
        self.assertEqual(d["fin"], datetime(2026, 3, 13, 16, 0, tzinfo=HORA_PERU))
        # la fecha en forma corta (como la lista) también vale, y "del 2026"
        self.assertEqual(con(startDate="13/03/2026 06:00 horas")["inicio"], datetime(2026, 3, 13, 6, 0, tzinfo=HORA_PERU))
        self.assertEqual(con(startDate="viernes, 13 de marzo del 2026 a las 06:00 horas")["inicio"],
                         datetime(2026, 3, 13, 6, 0, tzinfo=HORA_PERU))
        # las áreas con una abreviatura no se cortan en su punto
        texto = MASHCON_ROJO["hydrologicalWarning"]["description"]
        areas = con(description=texto.replace("BAMBAMARCA CHICO", "C.P. BAMBAMARCA CHICO"))["areas"]
        self.assertIn("C.P. BAMBAMARCA CHICO", areas)
        self.assertTrue(areas.endswith("MOLLEPAMPA."))
        # sin "Se recomienda", llegan hasta la frase siguiente del párrafo oficial
        areas = con(description=texto.replace("Se recomienda a la población", "Recomendamos a la población"))["areas"]
        self.assertTrue(areas.startswith("Las potenciales áreas de afectación"))
        self.assertTrue(areas.endswith("cercana al río."))
        # o hasta el final, si el párrafo termina ahí
        corto = texto[:texto.index(" Se recomienda")]
        self.assertTrue(con(description=corto)["areas"].endswith("MOLLEPAMPA."))
        self.assertIsNone(con(description="El SENAMHI informa ...")["areas"])
        self.assertIsNone(con(description=None)["areas"])
        # nivel y unidad
        self.assertIsNone(con(level={"code": 0, "name": "Sin nivel"})["nivel"])
        self.assertIsNone(con(level=None)["nivel"])
        self.assertIsNone(con(unit="metros sobre el nivel del mar")["unidad"])
        self.assertIsNone(con(unit="")["unidad"])
        # sin ascending, la tendencia sale de ascendingName; sin ninguno, None
        self.assertEqual(con(ascending=None)["tendencia"], "crecida")
        self.assertIsNone(con(ascending=None, ascendingName=None)["tendencia"])

    def test_leyendas(self):
        def con(leyendas):
            d = copy.deepcopy(MASHCON_ROJO)
            d["legends"] = leyendas
            r = sh.parsear_detalle(d)
            return r["significado_rojo"], r["sentido"]
        rojo = MASHCON_ROJO["legends"][0]
        self.assertEqual(rojo["code"], 4)
        otras = MASHCON_ROJO["legends"][1:]
        # el texto que se guarda es el del rojo, no el del nivel del aviso
        self.assertTrue(con(otras + [rojo])[0].startswith("Se espera desborde"))
        self.assertEqual(con(otras), (None, None))                                   # sin el rojo
        self.assertEqual(con(None), (None, None))
        self.assertEqual(con([dict(rojo, code="4")])[1], "crecida")
        self.assertEqual(con([dict(rojo, code=None, name="Extrema")])[1], "crecida")   # por el nombre
        self.assertEqual(con([dict(rojo, danger="  Se espera\n desborde ")])[0], "Se espera desborde")

    def test_numeros(self):
        self.assertEqual([sh._numero(x) for x in ("30.17", "18", "30,17", "1,234.5", "85.81", 7.44, 18)],
                         [30.17, 18.0, 30.17, 1234.5, 85.81, 7.44, 18.0])
        for raro in ("", "S/D", "1.2.3", "-3", "18 m3/s", -3.5, float("nan"), float("inf"), True, None, [1]):
            self.assertIsNone(sh._numero(raro), raro)


class TestDescarga(unittest.TestCase):
    def setUp(self):
        self.urls = []
        self.respuestas = {}

        def falso_get_bytes(url, max_bytes=None):
            self.urls.append((url, max_bytes))
            r = self.respuestas.get(url, b'{"status":true,"message":"Operaci\xc3\xb3n exitosa","data":[]}')
            if isinstance(r, Exception):
                raise r
            return r

        for p in (mock.patch.object(_http, "get_bytes", falso_get_bytes),
                  mock.patch.object(_http.time, "sleep", lambda s: None)):
            p.start()
            self.addCleanup(p.stop)
        self.pausas = 0

        def falsa_pausa():
            self.pausas += 1
        p = mock.patch.object(sh, "pausa", falsa_pausa)
        p.start()
        self.addCleanup(p.stop)

    def test_lista(self):
        self.respuestas[sh.VIGENTES_URL] = _crudo("senamhi_api_hidro_vigentes_20261218.json")
        lista = sh.bajar_lista(HOY)
        self.assertEqual(self.urls, [("https://servicios.senamhi.gob.pe/api/hydrology/warnings", sh.MAX_LISTA_BYTES),
                                     ("https://servicios.senamhi.gob.pe/api/hydrology/warnings/history?year=2026",
                                      sh.MAX_LISTA_BYTES),
                                     ("https://servicios.senamhi.gob.pe/api/hydrology/warnings/history?year=2025",
                                      sh.MAX_LISTA_BYTES)])
        self.assertEqual(self.pausas, 2)          # en serie y con pausa
        self.assertEqual([x["id"] for x in lista.vigentes], [71162, 71148])
        self.assertEqual(lista.historial, {2026: [], 2025: []})

    def test_lista_en_enero_pide_el_año_anterior(self):
        sh.bajar_lista(date(2027, 1, 1))
        self.assertEqual([u for u, _ in self.urls][1:], [sh.HISTORIAL_URL.format(anio=2027),
                                                         sh.HISTORIAL_URL.format(anio=2026)])

    def test_lista_rara(self):
        url = sh.HISTORIAL_URL.format(anio=2025)
        for cuerpo, mensaje in ((b"<html>Redirigiendo a observatorio.senamhi.gob.pe</html>", "no es JSON"),
                                (b'{"status":false,"message":"Error interno","data":null}', "Error interno"),
                                (b'{"status":true,"data":{"items":[]}}', "trae data de tipo dict")):
            self.respuestas[url] = cuerpo
            with self.assertRaises(ValueError) as e:
                sh.bajar_lista(HOY)
            self.assertIn(mensaje, str(e.exception))
            self.assertIn(url, str(e.exception))

    def test_4xx_con_el_motivo_y_sin_reintentos(self):
        url = sh.DETALLE_URL.format(ca=71162, ce="000000")
        self.respuestas[url] = urllib.error.HTTPError(url, 404, "Not Found", {}, io.BytesIO(NO_EXISTE))
        with self.assertRaises(ValueError) as e:
            sh.bajar_detalle(71162, "000000")
        self.assertIn("HTTP 404", str(e.exception))
        self.assertIn("No existe un aviso hidrológico con el código 71,162 para esa estación", str(e.exception))
        self.assertEqual(len(self.urls), 1)

    def test_5xx_con_reintentos(self):
        error = urllib.error.HTTPError(sh.VIGENTES_URL, 503, "Unavailable", {}, io.BytesIO(b""))
        self.addCleanup(error.close)
        self.respuestas[sh.VIGENTES_URL] = error
        with self.assertRaises(urllib.error.HTTPError), self.assertLogs(_http.log, logging.WARNING):
            sh.bajar_lista(HOY)
        self.assertEqual(len(self.urls), _http.INTENTOS)

    def test_detalle(self):
        url = sh.DETALLE_URL.format(ca=67552, ce="220213")
        self.assertEqual(url, "https://servicios.senamhi.gob.pe/api/hydrology/warnings/67552?stationCode=220213")
        self.respuestas[url] = _crudo("senamhi_api_hidro_detalle_67552_mashcon_20261218.json")
        d = sh.bajar_detalle(67552, "220213")
        self.assertEqual(self.urls, [(url, sh.MAX_DETALLE_BYTES)])
        self.assertEqual(sh.parsear_detalle(d)["numero"], 1169)
        # un detalle que trae una lista en data no pasa
        self.respuestas[url] = b'{"status":true,"data":[]}'
        with self.assertRaises(ValueError):
            sh.bajar_detalle(67552, "220213")

    def test_detalle_con_reintentos(self):
        url = sh.DETALLE_URL.format(ca=67552, ce="220213")
        fallas = [OSError("timed out"), OSError("timed out")]

        def a_la_tercera(u, max_bytes=None):
            self.urls.append((u, max_bytes))
            if fallas:
                raise fallas.pop()
            return _crudo("senamhi_api_hidro_detalle_67552_mashcon_20261218.json")

        with mock.patch.object(_http, "get_bytes", a_la_tercera), self.assertLogs(_http.log, logging.WARNING):
            self.assertIn("hydrologicalWarning", sh.bajar_detalle(67552, "220213"))
        self.assertEqual(self.urls, [(url, sh.MAX_DETALLE_BYTES)] * _http.INTENTOS)

    def test_detalle_rechaza_un_codigo_raro(self):
        for raro in ("220213&x=1", "", "22 02", "../1"):
            with self.assertRaises(ValueError):
                sh.bajar_detalle(1, raro)
        self.assertEqual(self.urls, [])


# ---------------------------------------------------------------------------------------
# Respaldo: la capa de avisos vigentes del GeoServer
# ---------------------------------------------------------------------------------------
CAPA = _crudo("senamhi_geoserver_aviso_hidro_20261221.json")   # 21-12-2026 a las 14:02 de Lima: 71176 y 71148
AHORA_CAPA = datetime(2026, 12, 21, 19, 2, tzinfo=timezone.utc)


def _capa(*cambios: dict, quitar_id=False) -> bytes:
    """La capa real con cambios en las propiedades de cada aviso (en orden: 71176, 71148)."""
    fc = json.loads(CAPA)
    for f, c in zip(fc["features"], cambios):
        f["properties"].update(c)
        if quitar_id:
            f.pop("id")
    return json.dumps(fc).encode("utf-8")


class TestCapa(unittest.TestCase):
    def setUp(self):
        logging.disable(logging.WARNING)   # el conector avisa de lo que no entiende y _http de cada reintento
        self.addCleanup(logging.disable, logging.NOTSET)

    def test_la_muestra_real(self):
        leida = sh.leer_capa(CAPA, AHORA_CAPA)
        self.assertEqual((leida.vigentes_ilegibles, leida.historial_ilegibles), ([], 0))
        pachitea, requena = leida.filas
        self.assertEqual(pachitea, sh.FilaAviso(
            ca=71176, ce="231101", ce_api="231101", numero=1947,
            titulo="SITUACIÓN ACTUAL DEL NIVEL DEL RÍO PACHITEA - ESTACIÓN PUERTO INCA", vigente=True,
            inicio_dia=date(2026, 12, 21), fin_dia=date(2026, 12, 21), duracion_h=None, nivel=3,
            sentido="indeterminado", inicio=datetime(2026, 12, 21, 6, tzinfo=HORA_PERU), fin=None, emision=None,
            rio=None, estacion="PUERTO INCA", departamento="HUANUCO", lat=-9.384, lon=-74.968, sin_fin=True,
            significado_rojo=sh.LEYENDAS[0][2][4]))
        # el título no dice el sentido, pero la leyenda de su nivel (naranja de corto plazo) sí: es crecida, como su
        # detalle (ascending true y la misma leyenda: verificado el 21-12-2026)
        self.assertEqual(sh.sentido_del_aviso(pachitea.titulo, pachitea.significado_rojo), "crecida")
        self.assertEqual(pachitea.url, "https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/avisos-hidrologicos/"
                                       "71176?stationCode=231101")
        self.assertEqual((requena.ca, requena.nivel, requena.sentido, requena.inicio_dia, requena.fin_dia,
                          requena.significado_rojo),
                         (71148, 2, "crecida", date(2026, 12, 14), date(2026, 12, 21), sh.LEYENDAS[2][2][4]))

    def test_fin_dia_provisional(self):
        # la vista muestra un aviso sin fin 3 h desde visto_en: a las 23:30 de Lima el fin_dia ya es mañana
        tarde = datetime(2026, 12, 22, 4, 30, tzinfo=timezone.utc)
        self.assertEqual({f.fin_dia for f in sh.leer_capa(CAPA, tarde).filas}, {date(2026, 12, 22)})
        # y nunca antes de su inicio
        futuro = _capa({"fecha_hora": "2026-12-23T11:00:00Z"})
        self.assertEqual(sh.leer_capa(futuro, AHORA_CAPA).filas[0].fin_dia, date(2026, 12, 23))

    def test_leyendas(self):
        # cada texto es de un solo juego y el sentido de su rojo es el del juego
        textos = [t for _, _, juego in sh.LEYENDAS for t in juego.values()]
        self.assertEqual(len({sh._plano(t) for t in textos}), 12)
        for plazo, sentido, juego in sh.LEYENDAS:
            self.assertEqual(sh.sentido_del_detalle(juego[4]), sentido, plazo)
            for t in juego.values():
                self.assertEqual(sh.leyenda_roja(t), juego[4])
                self.assertEqual(sh.leyenda_roja("  " + t.upper().rstrip(".") + "  "), juego[4])
        self.assertIsNone(sh.leyenda_roja("Condiciones nuevas que nadie conoce."))
        self.assertIsNone(sh.leyenda_roja(None))
        # las leyendas de los detalles reales de las muestras son de estos juegos
        for d in (MASHCON_ROJO, NAPO_DESCENSO, ENAPU_SITUACION, REQUENA, PACHITEA):
            rojo = sh.parsear_detalle(d)["significado_rojo"]
            self.assertEqual(sh.leyenda_roja(rojo), rojo)

    def test_avisos_que_no_se_entienden(self):
        casos = (({"nivel": 4}, "sin nivel legible"),
                 ({"color_text": "ROJO"}, "el nivel 2 y el color 'ROJO' no coinciden"),
                 ({"fecha_hora": "2026-12-21T11:00:00"}, "sin fecha_hora legible"),      # sin zona horaria
                 ({"id_aviso": None, "titulo": ""}, "el 1.º de la capa: sin id_aviso, titulo legibles"),
                 ({"url_centros_pob": "http://x/asignado/250101"}, "la url es de la estación 250101 y el punto de la 231101"))
        for cambio, motivo in casos:
            leida = sh.leer_capa(_capa(cambio), AHORA_CAPA)
            self.assertEqual([f.ca for f in leida.filas], [71148], cambio)
            self.assertEqual(len(leida.vigentes_ilegibles), 1, cambio)
            self.assertIn(motivo, leida.vigentes_ilegibles[0])
        # el código sale de la url aunque falte el id del punto; sin ninguno de los dos, no se entiende
        leida = sh.leer_capa(_capa({}, {}, quitar_id=True), AHORA_CAPA)
        self.assertEqual([f.ce_api for f in leida.filas], ["231101", "250101"])
        leida = sh.leer_capa(_capa({"url_centros_pob": None}, quitar_id=True), AHORA_CAPA)
        self.assertIn("sin código de estación legible", leida.vigentes_ilegibles[0])

    def test_codigo_cambiado_se_guarda_con_el_viejo(self):
        viejo, nuevo = next(iter(sh.CODIGOS_CAMBIADOS.items()))
        cuerpo = _capa({"url_centros_pob": f"http://phisis.senamhi.gob.pe:8765/cenpoblado/asignado/{nuevo}"})
        fc = json.loads(cuerpo)
        fc["features"][0]["id"] = f"aviso_hidro_pub.{nuevo}"
        f = sh.leer_capa(json.dumps(fc).encode(), AHORA_CAPA).filas[0]
        self.assertEqual((f.ce, f.ce_api), (viejo, nuevo))

    def test_capa_con_otra_forma(self):
        xml = b'<?xml version="1.0" ?><ServiceExceptionReport version="1.2.0"></ServiceExceptionReport>'
        for cuerpo in (xml, b'{"type": "Feature"}', b'{"type": "FeatureCollection", "features": {}}'):
            with self.assertRaises(ValueError, msg=cuerpo[:20]):
                sh.leer_capa(cuerpo, AHORA_CAPA)
        # una capa vacía se devuelve vacía: decidir qué significa le toca a la tarea
        vacia = sh.leer_capa(b'{"type": "FeatureCollection", "features": []}', AHORA_CAPA)
        self.assertEqual((vacia.filas, vacia.vigentes_ilegibles), ([], []))

    def test_capa_recortada(self):
        # Un tope de la GeoServer corta la respuesta sin error y totalFeatures dice cuántos avisos encontró la
        # consulta: leída como venía, la tarea podía apagar el que faltaba.
        fc = json.loads(CAPA)
        fc["features"] = fc["features"][:1]
        with self.assertRaisesRegex(ValueError, "devolvió 1 de 2 avisos: la respuesta vino recortada"):
            sh.leer_capa(json.dumps(fc).encode(), AHORA_CAPA)

    def test_descarga_con_dos_intentos(self):
        pedidos = []

        def falso_get_bytes(url, max_bytes=None):
            pedidos.append((url, max_bytes))
            raise urllib.error.URLError(TimeoutError("timed out"))
        with mock.patch.object(_http, "get_bytes", falso_get_bytes), mock.patch.object(_http.time, "sleep"), \
                self.assertRaises(urllib.error.URLError):
            sh.bajar_capa(AHORA_CAPA)
        self.assertEqual(pedidos, [(sh.CAPA_URL, sh.MAX_CAPA_BYTES)] * sh.INTENTOS_CAPA)
        self.assertEqual(sh.CAPA_URL, "https://idesep.senamhi.gob.pe/geoserver/ows?service=WFS&version=1.0.0"
                                      "&request=GetFeature&typeName=g_dbphisis%3Aaviso_hidro_pub"
                                      "&outputFormat=application%2Fjson")
        with mock.patch.object(_http, "get_bytes", lambda url, max_bytes=None: CAPA):
            self.assertEqual(len(sh.bajar_capa(AHORA_CAPA).filas), 2)


class TestPausa(unittest.TestCase):
    def test_pausa(self):
        with mock.patch.object(sh.time, "sleep") as dormir:
            sh.pausa()
        dormir.assert_called_once_with(sh.PAUSA_S)


if __name__ == "__main__":
    unittest.main()
