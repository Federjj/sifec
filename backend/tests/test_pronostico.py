"""
Pronóstico por localidad de SENAMHI: la API del observatorio (backend/connectors/senamhi_pronostico.py),
el catálogo de coordenadas (backend/data/localidades_senamhi.json y su semilla) y la tarea
'pronostico' con la BD simulada. Sin red ni psycopg: solo librería estándar.
"""
import io
import json
import logging
import re
import tempfile
import unittest
import urllib.error
from collections import Counter
from contextlib import ExitStack, contextmanager, redirect_stdout
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
from unittest import mock

from backend.connectors import _http
from backend.connectors import senamhi_pronostico as sp
from backend.connectors.senamhi import HORA_PERU
from backend.ingesta import pronostico as tarea
from backend.ingesta.guardar import SQL_LATIDO
from backend.mapas import semilla_localidades as semilla

MUESTRAS = Path(__file__).parent / "muestras"
# GET /api/citizens/summary/forecasts/national del 18-12-2026 a las 19:09 (hora de Perú), tal como
# llegó pero con 114 de las 277 zonas: todas las de Cajamarca, Loreto (atrasadas: traen la emisión
# del 16), San Martín, Madre de Dios y Cusco, las 24 localidades de las ciudades del selector y 16
# más (sin punto en el catálogo, con el ícono diciendo más que el texto o con el punto lejos).
NACIONAL = (MUESTRAS / "senamhi_api_pronostico_nacional_20261218.json").read_bytes()
# GET /api/citizens/summary en Cajamarca (el testigo) y en Iquitos, a la misma hora: el id de cada
# día trae la emisión.
RESUMENES = [MUESTRAS / "senamhi_api_pronostico_resumen_cajamarca_20261218.json",
             MUESTRAS / "senamhi_api_pronostico_resumen_iquitos_20261218.json"]

HOY = date(2026, 12, 18)
# 18-12-2026 a las 19:00 en Lima (00:00Z del 19): hoy es el 18 y la emisión vigente es la del 17 en la noche
AHORA = datetime(2026, 12, 19, 0, 0, tzinfo=timezone.utc)
EMISION = date(2026, 12, 17)
CAJAMARCA = ["06-0011", "06-0033", "06-0064", "06-0065", "06-0122", "06-0123", "06-0124", "06-0127",
             "06-0209", "06-0274", "06-0275", "06-0276", "06-0277", "06-0278", "06-0320", "06-0321", "06-0381"]
# Localidad de SENAMHI de cada ciudad del frontend (frontend/src/data/cities.js; Lima y Callao comparten).
CIUDADES = {"Cajamarca": "06-0011", "Lima": "15-0001", "Callao": "15-0001", "Arequipa": "04-0018",
            "Trujillo": "13-0005", "Chiclayo": "14-0004", "Piura": "20-0003", "Iquitos": "16-0021",
            "Cusco": "08-0019", "Huancayo": "12-0028", "Pucallpa": "25-0024", "Tacna": "23-0010",
            "Ica": "11-0029", "Puno": "21-0030", "Ayacucho": "05-0017", "Huánuco": "10-0014",
            "Huaraz": "02-0013", "Moyobamba": "22-0059", "Abancay": "03-0031", "Huancavelica": "09-0016",
            "Cerro de Pasco": "19-0060", "Moquegua": "18-0035", "Tumbes": "24-0002",
            "Chachapoyas": "01-0012", "Puerto Maldonado": "17-0027"}
URL_NACIONAL = "https://servicios.senamhi.gob.pe/api/citizens/summary/forecasts/national"
URL_TESTIGO = "https://servicios.senamhi.gob.pe/api/citizens/summary?latitude=-7.1621&longitude=-78.5109"
MESES = ("Ene", "Feb", "Mar", "Abr", "May", "Jun", "Jul", "Ago", "Set", "Oct", "Nov", "Dic")
TESTIGO = sp.Testigo(zona="0011", emision=EMISION, horizonte=3)   # el de la muestra de Cajamarca


def _cuerpo() -> dict:
    """La muestra como objeto, para cambiarla en una prueba."""
    return json.loads(NACIONAL)


def _leer(datos=NACIONAL, hoy=HOY, minimo=1, testigo=None):
    """parsear con MIN_LOCALIDADES bajado (la muestra trae 114 de las 277 zonas)."""
    if isinstance(datos, dict):
        datos = json.dumps(datos, ensure_ascii=False)
    with mock.patch.object(sp, "MIN_LOCALIDADES", minimo):
        return sp.parsear(datos, hoy, testigo)


def _zona(cuerpo: dict, codigo: str) -> dict:
    dp, zona = codigo.split("-")
    return next(z for z in cuerpo["data"] if z["departmentCode"] == dp and z["zoneCode"] == zona)


def _localidad(pron: sp.Pronostico, codigo: str) -> sp.Localidad:
    return next(loc for loc in pron.localidades if loc.codigo == codigo)


def _correr_dias(zona: dict, n: int) -> None:
    """Corre n días las fechas de una zona (como si su oficina ya hubiera emitido el pronóstico siguiente)."""
    for d in zona["days"]:
        d["date"] = (date.fromisoformat(d["date"]) + timedelta(days=n)).isoformat()


def _todos_los_dias(cuerpo: dict) -> list[dict]:
    return [d for z in cuerpo["data"] for d in z["days"]]


def _con_horizonte(emision: date, horizonte: int, hoy: date) -> dict:
    """
    La muestra como si todas las zonas vinieran de una emisión de `horizonte` días (emision + 1 a
    emision + horizonte), vista `hoy`: la API ya descartó los días pasados.
    """
    cuerpo = _cuerpo()
    for z in cuerpo["data"]:
        modelo = z["days"][0]
        fechas = [emision + timedelta(days=i) for i in range(1, horizonte + 1)]
        z["days"] = [{**modelo, "date": f.isoformat()} for f in fechas if f >= hoy]
    return cuerpo


def _resumen(emision: date, numeros: list[int], zona: str = "0011") -> dict:
    """La respuesta de /citizens/summary de Cajamarca (muestra) rehecha: un día por número, de esa emisión."""
    cuerpo = json.loads(RESUMENES[0].read_bytes())
    modelo = cuerpo["data"]["todayWeatherForecast"]
    dias = []
    for n in numeros:
        f = emision + timedelta(days=n)
        dias.append({**modelo, "id": f"037|SENA|{emision.isoformat()}|N|{n}|{zona}",
                     "date": f"{MESES[f.month - 1]} {f.day}"})
    cuerpo["data"]["todayWeatherForecast"], cuerpo["data"]["nextDaysWeatherForecast"] = dias[0], dias[1:]
    return cuerpo


def _http_falso(respuestas: dict):
    """get_bytes que responde por URL (bytes, o una excepción que lanza)."""
    def get_bytes(url, max_bytes=None):
        r = respuestas[url]
        if isinstance(r, Exception):
            raise r
        return r
    return get_bytes


class TestApi(unittest.TestCase):
    def test_muestra(self):
        p = _leer()
        self.assertEqual((p.emision, p.horizonte), (EMISION, 3))
        self.assertEqual(p.problemas, [])
        self.assertEqual((len(p.localidades), sum(len(loc.dias) for loc in p.localidades)), (114, 325))
        self.assertEqual(sorted(loc.codigo for loc in p.localidades if loc.dp == "06"), sorted(CAJAMARCA))
        caj = _localidad(p, "06-0011")
        self.assertEqual((caj.dp, caj.localidad, caj.nombre_senamhi, caj.lat, caj.lon),
                         ("06", "0011", "CAJAMARCA - CAJAMARCA", -7.1621, -78.5109))
        self.assertEqual([(d.fecha, d.icono, d.tmax, d.tmin) for d in caj.dias],
                         [(date(2026, 12, 18), "006", 25, 11), (date(2026, 12, 19), "007", 25, 11),
                          (date(2026, 12, 20), "009", 23, 10)])
        self.assertEqual(caj.dias[0].texto, "Cielo con nubes dispersas variando a cielo nublado parcial "
                                            "durante el día con tendencia a lluvia ligera.")
        # el nombre de la página vieja: zoneName (con sus tildes) y el departamento sin tildes
        nombres = {loc.codigo: loc.nombre_senamhi for loc in p.localidades}
        self.assertEqual((nombres["06-0321"], nombres["15-0001"], nombres["22-0059"], nombres["02-0013"]),
                         ("ENCAÑADA - CAJAMARCA", "LIMA OESTE / CALLAO - LIMA", "MOYOBAMBA - SAN MARTIN",
                          "HUARAZ - ANCASH"))
        # Loreto: la API ya descartó el 17, que también era de su emisión
        self.assertEqual({tuple(d.fecha.day for d in loc.dias) for loc in p.localidades if loc.dp == "16"},
                         {(18, 19)})

    def test_emision_es_el_ultimo_dia_menos_el_horizonte(self):
        p = _leer()
        self.assertEqual(Counter(sp.emision_localidad(loc) for loc in p.localidades),
                         {EMISION: 97, date(2026, 12, 16): 17})
        self.assertEqual({sp.emision_localidad(loc) for loc in p.localidades if loc.dp == "16"},
                         {date(2026, 12, 16)})
        # lo mismo que dice el id interno de /citizens/summary: 'oficina|SENA|emisión|N|día|zona'
        for ruta in RESUMENES:
            testigo = sp.leer_testigo(ruta.read_bytes(), HOY)
            loc = next(x for x in p.localidades if x.localidad == testigo.zona)
            self.assertEqual(sp.emision_localidad(loc, testigo.horizonte), testigo.emision, ruta.name)
            # y el número del día es la distancia a la emisión (Iquitos: 2 y 3; el 1, el 17, ya pasó)
            datos = json.loads(ruta.read_text(encoding="utf-8"))["data"]
            ids = [d["id"].split("|") for d in [datos["todayWeatherForecast"], *datos["nextDaysWeatherForecast"]]]
            self.assertEqual([int(i[4]) for i in ids],
                             [(d.fecha - testigo.emision).days for d in loc.dias], ruta.name)

    def test_emision_la_mas_repetida(self):
        cuerpo = _cuerpo()
        al_dia = [z for z in cuerpo["data"] if z["departmentCode"] != "16"]   # las 97 de la emisión del 17
        for z in al_dia[:40]:   # 40 ya con la del 18 (19, 20 y 21): siguen ganando las del 17
            _correr_dias(z, 1)
        self.assertEqual(_leer(cuerpo).emision, EMISION)
        for z in al_dia[40:]:   # ya todas, menos Loreto
            _correr_dias(z, 1)
        self.assertEqual(_leer(cuerpo).emision, date(2026, 12, 18))
        # si empatan, la más reciente
        dos = {**cuerpo, "data": [al_dia[0], _zona(cuerpo, "16-0021")]}
        self.assertEqual(_leer(dos).emision, date(2026, 12, 18))

    def test_un_dia_despues_del_horizonte(self):
        # hoy + 4: ninguna emisión de 3 días de hasta hoy llega ahí. Se descarta ese día y se anota.
        cuerpo = _cuerpo()
        dias = _zona(cuerpo, "06-0011")["days"]
        dias.append({**dias[-1], "date": "2026-12-22"})
        for testigo in (None, TESTIGO):
            p = _leer(cuerpo, testigo=testigo)
            self.assertEqual(p.problemas, ["06-0011 CAJAMARCA - CAJAMARCA: fecha 2026-12-22 fuera de 2026-12-11 "
                                           "a 2026-12-21"])
            self.assertEqual([d.fecha.day for d in _localidad(p, "06-0011").dias], [18, 19, 20])
            self.assertEqual(p.emision, EMISION)

    def test_horizonte_de_4_y_5_dias_con_el_testigo(self):
        # Hasta hoy cada emisión cubrió 3 días, pero la documentación hablaba de "3 a 5": con el
        # testigo, la emisión sale bien el día de la emisión y los siguientes (la API ya descartó los pasados).
        e = date(2026, 12, 23)   # miércoles, antes de Navidad (hipotético)
        for horizonte in (4, 5):
            for k in range(horizonte):
                hoy = e + timedelta(days=k)
                with self.subTest(horizonte=horizonte, hoy=hoy):
                    p = _leer(_con_horizonte(e, horizonte, hoy), hoy=hoy, testigo=sp.Testigo("0011", e, horizonte))
                    self.assertEqual((p.emision, p.horizonte, p.problemas), (e, horizonte, []))
                    self.assertEqual({len(loc.dias) for loc in p.localidades}, {min(horizonte, horizonte - k + 1)})
            # sin el testigo (3 días por emisión) se ve el día de la emisión: los últimos quedan fuera
            with self.subTest(horizonte=horizonte, testigo=None), \
                    self.assertRaisesRegex(ValueError, r"cambió: 114 de 114 zonas no se entienden \(03-0031 ABANCAY - "
                                                       r"APURIMAC: fecha 2026-12-27 fuera de 2026-12-16 a 2026-12-26"):
                _leer(_con_horizonte(e, horizonte, e), hoy=e)

    def test_horizonte_mas_largo_sin_testigo_es_falla(self):
        # leída el 16, la muestra parece de 4 días: el día 20 queda fuera para las 97 zonas al día
        with self.assertRaisesRegex(ValueError, r"cambió: 97 de 114 zonas no se entienden \(03-0031 ABANCAY - "
                                                r"APURIMAC: fecha 2026-12-20 fuera de 2026-12-09 a 2026-12-19"):
            _leer(hoy=date(2026, 12, 16))

    def test_testigo_que_no_coincide(self):
        # el testigo ya con la emisión del 18 y la API del país todavía con la del 17 (el cambio de la
        # noche llegó a una antes que a la otra): se anota primero y se usa igual su horizonte
        p = _leer(testigo=sp.Testigo("0011", date(2026, 12, 18), 3))
        self.assertEqual(p.emision, EMISION)
        self.assertEqual(p.problemas, ["06-0011 CAJAMARCA - CAJAMARCA: la API del país llega al 2026-12-20 y el "
                                       "testigo dice emisión 2026-12-18 con 3 días: no coinciden (¿cambio de "
                                       "emisión a medias?)"])
        p = _leer(testigo=sp.Testigo("9999", EMISION, 3))
        self.assertEqual(p.problemas, ["la zona 9999 del testigo no trae días en la API del país: la emisión no "
                                       "se pudo verificar"])
        # va después de los caracteres ilegibles y antes de lo de cada zona
        cuerpo = _cuerpo()
        _zona(cuerpo, "06-0124")["days"][1]["date"] = "19/12/2026"
        datos = json.dumps(cuerpo, ensure_ascii=False).encode("utf-8").replace("ENCAÑADA".encode(), b"\xffENCA")
        problemas = _leer(datos, testigo=sp.Testigo("9999", EMISION, 3)).problemas
        self.assertEqual([x[:20] for x in problemas], ["la respuesta trae 1 ", "la zona 9999 del tes",
                                                       "06-0124 JAEN - CAJAM"])

    def test_respuesta_que_no_es_la_esperada(self):
        casos = [
            (b"<html><body>Mantenimiento</body></html>", "no devolvió JSON legible"),
            (b'{"status": false, "message": "Error interno", "trace": "x", "data": null}',
             r"respondió status=False \(message='Error interno'\)"),
            (b'{"status": "true", "data": []}', "respondió status='true'"),
            (b"[]", "respondió status='list'"),
            (b'{"status": true, "message": null, "data": {"zonas": []}}', "'data' es dict, no una lista de zonas"),
        ]
        for datos, mensaje in casos:
            with self.subTest(datos=datos), self.assertRaisesRegex(ValueError, mensaje):
                _leer(datos)

    def test_pocas_o_demasiadas_zonas(self):
        with self.assertRaisesRegex(ValueError, r"trae 114 zonas \(se esperan de 200 a 400\)$"):
            sp.parsear(NACIONAL, HOY)   # sin bajar MIN_LOCALIDADES
        with mock.patch.object(sp, "MAX_LOCALIDADES", 113), self.assertRaisesRegex(ValueError, "trae 114 zonas"):
            _leer()
        with self.assertRaisesRegex(ValueError, "trae 0 zonas"):
            _leer(b'{"status": true, "message": null, "trace": null, "data": []}')

    def test_zonas_sin_dias(self):
        # la API descarta los días pasados: una zona que SENAMHI no renovó puede quedar sin ninguno.
        # No es un problema de lectura (no cuenta para la falla), pero se anota.
        cuerpo = _cuerpo()
        for z in cuerpo["data"]:
            if z["departmentCode"] == "16":
                z["days"] = []
        p = _leer(cuerpo)
        self.assertEqual((len(p.localidades), p.emision), (97, EMISION))
        [linea] = p.problemas
        self.assertTrue(linea.startswith("17 zonas sin días desde hoy: 16-0223, 16-0058, "), linea)
        self.assertTrue(linea.endswith(" ..."), linea)
        # tampoco cuentan contra el mínimo, que es de zonas: con 100 de 114 atrasadas, las otras 14 se leen
        cuerpo = _cuerpo()
        for z in cuerpo["data"][:100]:
            z["days"] = []
        p = _leer(cuerpo, minimo=100)
        self.assertEqual(len(p.localidades), 14)
        self.assertTrue(p.problemas[0].startswith("100 zonas sin días desde hoy: 03-0031, 08-0038, "))
        # ninguna con días (SENAMHI no emitió en más días de los que cubre su emisión): falla y dice por qué
        for z in cuerpo["data"]:
            z["days"] = []
        with self.assertRaisesRegex(ValueError, r"no trae días desde hoy \(2026-12-18\) en ninguna de sus 114 zonas: "
                                                r"¿SENAMHI no publicó\?$"):
            _leer(cuerpo)

    def test_zona_ilegible_va_a_problemas(self):
        cuerpo = _cuerpo()
        bamba, caj = _zona(cuerpo, "06-0123"), _zona(cuerpo, "06-0011")
        cuerpo["data"][0]["departmentCode"] = "99"                     # Abancay
        cuerpo["data"][1] = "ACOMAYO"                                  # no es un objeto
        del bamba["zoneName"]
        cuerpo["data"].append(json.loads(json.dumps(caj)))             # repetida
        p = _leer(cuerpo)
        self.assertEqual(len(p.localidades), 111)
        self.assertNotIn("06-0123", [loc.codigo for loc in p.localidades])
        self.assertEqual(p.problemas, [
            "zona 1: departamento, código o nombre ilegible (departmentCode='99', zoneCode='0031', "
            "zoneName='ABANCAY')",
            "zona 2: es str, no un objeto",
            f"zona {cuerpo['data'].index(bamba) + 1}: departamento, código o nombre ilegible "
            "(departmentCode='06', zoneCode='0123', zoneName=None)",
            "06-0011 CAJAMARCA - CAJAMARCA: repetida en la respuesta (queda la primera)"])

    def test_demasiados_problemas_es_falla(self):
        cuerpo = _cuerpo()
        for z in cuerpo["data"][:12]:   # 12 de 114 > 10 %
            z["zoneCode"] = "X"
        with self.assertRaisesRegex(ValueError, r"cambió: 12 de 114 zonas no se entienden \(zona 1: "):
            _leer(cuerpo)
        cuerpo = _cuerpo()
        for z in cuerpo["data"][:11]:   # 11 no pasa del 10 %
            z["zoneCode"] = "X"
        self.assertEqual(len(_leer(cuerpo).localidades), 103)

    def test_la_falla_dice_que_cambio(self):
        # una clave de la zona o del día renombrada en todas: el mensaje (y el latido) dice cuál
        casos = [("departmentCode", r"zona 1: departamento, código o nombre ilegible \(departmentCode=None, "
                                    r"zoneCode='0031', zoneName='ABANCAY'\); zona 2: "),
                 ("days", r"03-0031 ABANCAY - APURIMAC: 'days' es NoneType, no una lista; 08-0038 "),
                 ("date", r"03-0031 ABANCAY - APURIMAC: fecha ilegible None; fecha ilegible None; ")]
        for clave, mensaje in casos:
            cuerpo = _cuerpo()
            for z in cuerpo["data"]:
                for x in (z["days"] if clave == "date" else [z]):
                    x[clave + "X"] = x.pop(clave)
            with self.subTest(clave=clave), \
                    self.assertRaisesRegex(ValueError, r"cambió: 114 de 114 zonas no se entienden \(" + mensaje):
                _leer(cuerpo)

    def test_fechas_ilegibles_o_repetidas(self):
        cuerpo = _cuerpo()
        bamba = _zona(cuerpo, "06-0123")["days"]
        bamba[2]["date"] = "2026-02-30"
        jaen = _zona(cuerpo, "06-0124")["days"]
        jaen[1]["date"] = "19/12/2026"
        jaen[2]["date"] = "2026-12-18"       # repite el 18: queda el primero
        jaen.append("20 de diciembre")
        p = _leer(cuerpo)
        self.assertEqual([d.fecha.day for d in _localidad(p, "06-0123").dias], [18, 19])
        self.assertEqual([(d.fecha.day, d.icono) for d in _localidad(p, "06-0124").dias], [(18, "002")])
        self.assertEqual(p.problemas, [
            "06-0123 BAMBAMARCA - CAJAMARCA: fecha ilegible '2026-02-30'",
            "06-0124 JAEN - CAJAMARCA: fecha ilegible '19/12/2026'; día 2026-12-18 repetido (queda el primero); "
            "un día es str"])

    def test_dias_en_orden(self):
        cuerpo = _cuerpo()
        _zona(cuerpo, "06-0011")["days"].reverse()
        self.assertEqual([d.fecha.day for d in _localidad(_leer(cuerpo), "06-0011").dias], [18, 19, 20])

    def test_cambio_de_anio(self):
        # la emisión del 31-12 cubre del 1 al 3 de enero (la de Loreto, del 30-12, el 1 y el 2)
        cuerpo = _cuerpo()
        for z in cuerpo["data"]:
            _correr_dias(z, 14)
        testigo = json.dumps(_resumen(date(2026, 12, 31), [1, 2, 3]))   # etiquetas 'Ene 1' a 'Ene 3'
        for hoy in (date(2026, 12, 31), date(2027, 1, 1)):
            with self.subTest(hoy=hoy):
                p = _leer(cuerpo, hoy=hoy, testigo=sp.leer_testigo(testigo, hoy))
                self.assertEqual((p.emision, p.horizonte, p.problemas), (date(2026, 12, 31), 3, []))
                self.assertEqual([d.fecha for d in _localidad(p, "06-0011").dias],
                                 [date(2027, 1, 1), date(2027, 1, 2), date(2027, 1, 3)])
                self.assertEqual({sp.emision_localidad(loc) for loc in p.localidades if loc.dp == "16"},
                                 {date(2026, 12, 30)})

    def test_temperaturas(self):
        cuerpo = _cuerpo()
        caj = _zona(cuerpo, "06-0011")["days"]
        caj[0]["maxTemperature"] = "75"          # fuera de rango
        caj[1]["maxTemperature"] = "100"         # tres cifras: fuera de rango, no 10
        caj[1]["minTemperature"] = ""            # sin dato
        caj[2]["minTemperature"] = "30"          # mínima mayor que la máxima (23): no se sabe cuál está mal
        bamba = _zona(cuerpo, "06-0123")["days"]
        bamba[0]["maxTemperature"] = "21.6"      # con decimales: al entero más cercano
        bamba[0]["minTemperature"] = None        # sin dato
        bamba[1]["maxTemperature"] = 22          # número en vez de texto
        bamba[1]["minTemperature"] = "--"        # sin cifras: sin dato
        bamba[2]["temperatureUnit"] = "°F"       # otra unidad: se descarta el día y se anota
        chota = _zona(cuerpo, "06-0033")["days"]
        chota[0]["minTemperature"] = " -3 "
        chota[1]["temperatureUnit"] = "ºC"       # con el indicador ordinal en vez del signo de grado
        chota[2]["maxTemperature"] = "S/D"       # sin cifras: sin dato
        benito = _zona(cuerpo, "06-0064")["days"]
        benito[0]["maxTemperature"] = "28°C"     # con cifras pero no es un número: ilegible, se descarta el día
        p = _leer(cuerpo)
        temps = lambda c: [(d.tmax, d.tmin) for d in _localidad(p, c).dias]   # noqa: E731
        self.assertEqual(temps("06-0011"), [(None, 11), (None, None), (None, None)])
        self.assertEqual(temps("06-0123"), [(22, None), (22, None)])
        self.assertEqual(temps("06-0033"), [(22, -3), (22, 13), (None, 13)])
        self.assertEqual([d.fecha.day for d in _localidad(p, "06-0064").dias], [19, 20])
        self.assertEqual(p.problemas, ["06-0123 BAMBAMARCA - CAJAMARCA: 2026-12-20: temperaturas en '°F'",
                                       "06-0064 SAN BENITO - CAJAMARCA: 2026-12-18: ilegible "
                                       "maxTemperature='28°C'"])

    def test_texto_e_icono(self):
        cuerpo = _cuerpo()
        dias = _zona(cuerpo, "06-0011")["days"]
        dias[0]["description"] = "  Cielo   nublado\ncon lluvia &amp; neblina. " + "x" * 700
        dias[1]["iconCode"] = "6"           # no es de 3 cifras: ilegible, se descarta el día
        dias[2]["iconCode"] = None          # sin dato
        dias[2]["description"] = None       # sin texto
        p = _leer(cuerpo)
        caj = _localidad(p, "06-0011")
        self.assertTrue(caj.dias[0].texto.startswith("Cielo nublado con lluvia & neblina. xxx"))
        self.assertEqual(len(caj.dias[0].texto), sp.MAX_TEXTO)
        self.assertEqual([(d.fecha.day, d.icono, d.texto) for d in caj.dias[1:]], [(20, None, "")])
        self.assertEqual(p.problemas, ["06-0011 CAJAMARCA - CAJAMARCA: 2026-12-19: ilegible iconCode='6'"])

    def test_claves_del_dia(self):
        for clave in ("description", "iconCode", "maxTemperature", "minTemperature"):
            with self.subTest(clave=clave):
                # falta en un día: se descarta ese día (en la BD queda lo que había) y se anota
                cuerpo = _cuerpo()
                del _zona(cuerpo, "06-0011")["days"][0][clave]
                p = _leer(cuerpo)
                self.assertEqual([d.fecha.day for d in _localidad(p, "06-0011").dias], [19, 20])
                self.assertEqual(p.problemas, [f"06-0011 CAJAMARCA - CAJAMARCA: 2026-12-18: sin {clave}"])
                # renombrada en todos: la API cambió (antes pasaba callada, con el texto, el ícono o la
                # temperatura vacíos en todas las filas)
                cuerpo = _cuerpo()
                for d in _todos_los_dias(cuerpo):
                    d[clave + "Text"] = d.pop(clave)
                with self.assertRaisesRegex(ValueError, r"cambió: 114 de 114 zonas no se entienden \(03-0031 ABANCAY "
                                                        rf"- APURIMAC: 2026-12-18: sin {clave}; "):
                    _leer(cuerpo)
        # sin temperatureUnit se supone °C
        cuerpo = _cuerpo()
        for d in _todos_los_dias(cuerpo):
            del d["temperatureUnit"]
        self.assertEqual(_leer(cuerpo).problemas, [])

    def test_valores_ilegibles(self):
        casos = [("iconCode", lambda v: int(v), "iconCode=6"),
                 ("iconCode", lambda v: f"icon{v}.png", "iconCode='icon006.png'"),
                 ("maxTemperature", lambda v: v + "°C", "maxTemperature='25°C'"),
                 ("minTemperature", lambda v: {"valor": v}, "minTemperature={'valor': '11'}"),
                 ("description", lambda v: 25, "description=25")]
        for clave, cambio, linea in casos:
            with self.subTest(linea=linea):
                cuerpo = _cuerpo()
                d = _zona(cuerpo, "06-0011")["days"][0]
                d[clave] = cambio(d[clave])
                p = _leer(cuerpo)
                self.assertEqual([d.fecha.day for d in _localidad(p, "06-0011").dias], [19, 20])
                self.assertEqual(p.problemas, [f"06-0011 CAJAMARCA - CAJAMARCA: 2026-12-18: ilegible {linea}"])
                cuerpo = _cuerpo()
                for d in _todos_los_dias(cuerpo):
                    d[clave] = cambio(d[clave])
                with self.assertRaisesRegex(ValueError, r"cambió: 114 de 114 zonas no se entienden \(03-0031 ABANCAY "
                                                        rf"- APURIMAC: 2026-12-18: ilegible {clave}="):
                    _leer(cuerpo)

    def test_sin_dato_se_acepta_pero_en_masa_es_falla(self):
        # vacío es "sin dato": el día se guarda igual
        cuerpo = _cuerpo()
        _zona(cuerpo, "06-0011")["days"][0].update(description="", iconCode=None, maxTemperature=None,
                                                    minTemperature="S/D")
        p = _leer(cuerpo)
        self.assertEqual(p.problemas, [])
        self.assertEqual(_localidad(p, "06-0011").dias[0], sp.Dia(fecha=HOY, icono=None, tmax=None, tmin=None, texto=""))
        # pero en más del 10 % de los días es un cambio de forma (la clave quedó y el dato se fue)
        for clave, vacio, que in (("description", "", "texto"), ("iconCode", None, "ícono"),
                                  ("maxTemperature", None, "máxima"), ("minTemperature", "", "mínima")):
            cuerpo = _cuerpo()
            for d in _todos_los_dias(cuerpo):
                d[clave] = vacio
            with self.subTest(clave=clave), \
                    self.assertRaisesRegex(ValueError, f"cambió: 325 de 325 días vienen sin {que}$"):
                _leer(cuerpo)
        # 32 de 325 días no pasan del 10 %; 33 sí
        cuerpo = _cuerpo()
        for d in _todos_los_dias(cuerpo)[:32]:
            d["description"] = ""
        self.assertEqual(len(_leer(cuerpo).localidades), 114)
        _todos_los_dias(cuerpo)[32]["description"] = None
        with self.assertRaisesRegex(ValueError, "33 de 325 días vienen sin texto"):
            _leer(cuerpo)

    def test_coordenadas(self):
        cuerpo = _cuerpo()
        _zona(cuerpo, "06-0011").update(latitude=-78.5109, longitude=-7.1621)   # cambiadas: fuera del Perú
        _zona(cuerpo, "06-0123").update(latitude=None)
        _zona(cuerpo, "06-0124").update(latitude="-5.70", longitude="-78.80")    # como texto: se acepta
        _zona(cuerpo, "06-0033").update(latitude=True, longitude=-78.6)
        _zona(cuerpo, "06-0064").update(latitude=0, longitude=0)
        _zona(cuerpo, "06-0065").update(latitude=float("nan"))
        del _zona(cuerpo, "06-0122")["longitude"]
        p = _leer(cuerpo)
        puntos = {loc.codigo: (loc.lat, loc.lon) for loc in p.localidades}
        for codigo in ("06-0011", "06-0123", "06-0033", "06-0064", "06-0065", "06-0122"):
            self.assertEqual(puntos[codigo], (None, None), codigo)
        self.assertEqual(puntos["06-0124"], (-5.7, -78.8))
        self.assertEqual(puntos["06-0320"], (-7.001, -78.851))   # sin cambios
        self.assertEqual(p.problemas, [])   # el punto no es obligatorio: manda el catálogo

    def test_byte_danado(self):
        # un byte inválido dentro de un texto: se reemplaza ese y se anota, el resto se lee igual
        i = NACIONAL.index("ENCAÑADA".encode("utf-8"))
        danada = NACIONAL[:i] + b"\xff" + NACIONAL[i:]
        p = _leer(danada)
        self.assertEqual(p.problemas, ["la respuesta trae 1 caracteres ilegibles (se reemplazaron por U+FFFD)"])
        self.assertEqual(_localidad(p, "06-0321").nombre_senamhi, "\ufffdENCAÑADA - CAJAMARCA")
        self.assertTrue(_localidad(p, "06-0011").dias[0].texto.endswith("durante el día con tendencia a lluvia ligera."))
        # la tarea lo ve en problemas
        respuestas = {URL_NACIONAL: danada, URL_TESTIGO: RESUMENES[0].read_bytes()}
        with mock.patch.object(_http, "get_bytes", _http_falso(respuestas)), mock.patch.object(sp, "MIN_LOCALIDADES", 1):
            self.assertEqual(sp.pronostico_pais(HOY).problemas, p.problemas)

    def test_descarga_con_reintentos_y_tope(self):
        pedidas = []

        def falso_get_bytes(url, max_bytes=None):
            pedidas.append((url, max_bytes))
            if len(pedidas) == 1:
                raise TimeoutError("timed out")   # una falla de red: se reintenta
            return NACIONAL if url == URL_NACIONAL else RESUMENES[0].read_bytes()

        with mock.patch.object(_http, "get_bytes", falso_get_bytes), mock.patch.object(_http.time, "sleep"), \
                mock.patch.object(sp, "MIN_LOCALIDADES", 1), self.assertLogs(_http.log, "WARNING"):
            p = sp.pronostico_pais(HOY)
        self.assertEqual((len(p.localidades), p.emision, p.horizonte, p.problemas), (114, EMISION, 3, []))
        self.assertEqual(pedidas, [(URL_NACIONAL, sp.MAX_JSON_BYTES)] * 2 + [(URL_TESTIGO, sp.MAX_TESTIGO_BYTES)])

    def test_pronostico_pais_lee_el_horizonte_del_testigo(self):
        # viernes 25-12, emisión del miércoles 23 con 5 días: la API trae del 25 al 28 y el testigo, sus días 2 a 5
        e, hoy = date(2026, 12, 23), date(2026, 12, 25)
        respuestas = {URL_NACIONAL: json.dumps(_con_horizonte(e, 5, hoy)).encode(),
                      URL_TESTIGO: json.dumps(_resumen(e, [2, 3, 4, 5])).encode()}
        with mock.patch.object(_http, "get_bytes", _http_falso(respuestas)), mock.patch.object(sp, "MIN_LOCALIDADES", 1):
            p = sp.pronostico_pais(hoy)
        self.assertEqual((p.emision, p.horizonte, p.problemas), (e, 5, []))

    def test_testigo_caido_o_ilegible_se_anota(self):
        # el testigo solo verifica: sin él se sigue con 3 días por emisión y se anota primero
        fallas = [(urllib.error.HTTPError(URL_TESTIGO, 404, "Not Found", {}, None), "HTTPError: HTTP Error 404: Not Found"),
                  (b"<html>Mantenimiento</html>", "ValueError: no es JSON"),
                  (json.dumps(_resumen(EMISION, [9])).encode(), "ValueError: horizonte de 9 días")]
        for respuesta, error in fallas:
            with self.subTest(error=error):
                respuestas = {URL_NACIONAL: NACIONAL, URL_TESTIGO: respuesta}
                with mock.patch.object(_http, "get_bytes", _http_falso(respuestas)), \
                        mock.patch.object(sp, "MIN_LOCALIDADES", 1):
                    p = sp.pronostico_pais(HOY)
                self.assertEqual((p.emision, p.horizonte, len(p.localidades), len(p.problemas)), (EMISION, 3, 114, 1))
                self.assertTrue(p.problemas[0].startswith(f"testigo (/citizens/summary) ilegible: {error}"),
                                p.problemas[0])
                self.assertTrue(p.problemas[0].endswith("; la emisión se deduce con 3 días por emisión, sin verificar"))
        # la API del país caída sí es falla
        respuestas = {URL_NACIONAL: urllib.error.HTTPError(URL_NACIONAL, 404, "Not Found", {}, None)}
        with mock.patch.object(_http, "get_bytes", _http_falso(respuestas)), self.assertRaises(urllib.error.HTTPError):
            sp.pronostico_pais(HOY)

    def test_testigo_con_dos_intentos(self):
        # una falla de red del testigo se reintenta una vez, no dos (la tarea tiene 300 s)
        respuestas = {URL_NACIONAL: NACIONAL, URL_TESTIGO: TimeoutError("timed out")}
        pedidas = []

        def falso(url, max_bytes=None):
            pedidas.append(url)
            return _http_falso(respuestas)(url, max_bytes)

        with mock.patch.object(_http, "get_bytes", falso), mock.patch.object(_http.time, "sleep") as dormir, \
                mock.patch.object(sp, "MIN_LOCALIDADES", 1), self.assertLogs(_http.log, "WARNING"):
            p = sp.pronostico_pais(HOY)
        self.assertEqual((pedidas, dormir.call_count), ([URL_NACIONAL, URL_TESTIGO, URL_TESTIGO], 1))
        self.assertTrue(p.problemas[0].startswith("testigo (/citizens/summary) ilegible: TimeoutError: timed out"))


class TestTestigo(unittest.TestCase):
    """/citizens/summary: la emisión y el horizonte salen de los ids de sus días."""

    def test_muestras(self):
        self.assertEqual(sp.leer_testigo(RESUMENES[0].read_bytes(), HOY), TESTIGO)
        # Iquitos, ya sin su día 1 (el 17): el horizonte sale del último número, no de cuántos quedan
        self.assertEqual(sp.leer_testigo(RESUMENES[1].read_bytes(), HOY),
                         sp.Testigo(zona="0021", emision=date(2026, 12, 16), horizonte=3))
        # con la muestra del país: la emisión verificada, sin problemas
        p = _leer(testigo=TESTIGO)
        self.assertEqual((p.emision, p.horizonte, p.problemas), (EMISION, 3, []))

    def test_testigo_que_no_se_cree(self):
        def variante(cambio):
            cuerpo = _resumen(EMISION, [1, 2, 3])
            cambio(cuerpo["data"], [cuerpo["data"]["todayWeatherForecast"], *cuerpo["data"]["nextDaysWeatherForecast"]])
            return json.dumps(cuerpo, ensure_ascii=False)

        casos = [
            ("<html>", "no es JSON"),
            ('{"status": false, "message": "x", "data": null}', r"status=False o 'data' no es un objeto"),
            (variante(lambda r, d: r.pop("nextDaysWeatherForecast")), "'nextDaysWeatherForecast' es NoneType"),
            (variante(lambda r, d: r.update(todayWeatherForecast=None, nextDaysWeatherForecast=[])), "no trae días"),
            (variante(lambda r, d: d[0].update(id="037-SENA-2026-12-17")), "id ilegible '037-SENA-2026-12-17'"),
            (variante(lambda r, d: d[0].pop("id")), "id ilegible None"),
            (variante(lambda r, d: d[0].update(id="037|SENA|2026-12-17|N|0|0011")), "id ilegible"),
            # si el id trajera la fecha del día y no la de la emisión, la etiqueta no cuadra
            (variante(lambda r, d: [x.update(id=x["id"].replace("2026-12-17", "2026-12-18")) for x in d]),
             r"el id '037\|SENA\|2026-12-18\|N\|1\|0011' dice 2026-12-19 y la etiqueta 'Dic 18'"),
            (variante(lambda r, d: d[0].update(date="18/12")), r"dice 2026-12-18 y la etiqueta '18/12'"),
            (variante(lambda r, d: d[1].update(id="037|SENA|2026-12-18|N|1|0011")),
             "ids de varias emisiones o zonas: 2026-12-17 0011, 2026-12-18 0011"),
            (variante(lambda r, d: d[2].update(id="037|SENA|2026-12-17|N|3|0012")),
             "ids de varias emisiones o zonas: 2026-12-17 0011, 2026-12-17 0012"),
            (json.dumps(_resumen(date(2026, 12, 10), [8])), r"horizonte de 8 días \(se esperan de 1 a 7\)"),
            (json.dumps(_resumen(date(2026, 12, 19), [1, 2, 3])), r"emisión 2026-12-19 posterior a hoy \(2026-12-18\)"),
        ]
        for datos, mensaje in casos:
            with self.subTest(mensaje=mensaje), self.assertRaisesRegex(ValueError, mensaje):
                sp.leer_testigo(datos, HOY)

    def test_etiquetas(self):
        for etiqueta, esperado in (("Dic 18", (12, 18)), ("Ene 1", (1, 1)), ("Set 5", (9, 5)), ("sep. 5", (9, 5)),
                                   ("Sept 30", (9, 30)), ("18 Dic", None), ("Xyz 3", None), (None, None)):
            self.assertEqual(sp._etiqueta(etiqueta), esperado, etiqueta)


class TestCatalogo(unittest.TestCase):
    """El catálogo revisado del repo (lo lee la tarea en producción)."""

    @classmethod
    def setUpClass(cls):
        cls.catalogo, cls.avisos = tarea.cargar_catalogo()
        cls.crudo = json.loads(tarea.CATALOGO.read_text(encoding="utf-8"))
        cls.pron = _leer()

    def test_condicion_de_aceptacion(self):
        self.assertEqual(self.avisos, [])
        faltan = [c for c in CAJAMARCA + sorted(set(CIUDADES.values())) if c not in self.catalogo]
        self.assertEqual(faltan, [])
        self.assertEqual((self.catalogo["06-0011"]["lat"], self.catalogo["06-0011"]["lon"]), (-7.1675, -78.49309))
        # San Miguel de Pallaques es la CO de San Miguel, no la homónima de San Ignacio
        self.assertEqual((self.catalogo["06-0320"]["lat"], self.catalogo["06-0320"]["lon"]), (-6.99684, -78.85308))

    def test_formato(self):
        self.assertRegex(self.crudo["generado"], r"^\d{4}-\d{2}-\d{2}$")
        for codigo, e in self.crudo["localidades"].items():
            self.assertRegex(codigo, r"^\d{2}-\d{4}$")
            self.assertEqual(set(e), {"nombre_senamhi", "lat", "lon", "ubicacion"}, codigo)
            self.assertTrue(e["ubicacion"].startswith(("estación SENAMHI ", "ciudad (centro aproximado)")), codigo)

    def test_codigos_y_nombres_de_la_api(self):
        # departmentCode + '-' + zoneCode es el código del catálogo y zoneName + ' - ' + departamento,
        # su nombre: todas las zonas de la muestra están, con punto o en sin_ubicar (en vivo, las 277; desde el
        # 19-12-2026 todas con punto)
        sin = dict(s.split(" ", 1) for s in self.crudo["sin_ubicar"])
        for loc in self.pron.localidades:
            nombre = self.catalogo[loc.codigo]["nombre_senamhi"] if loc.codigo in self.catalogo else sin[loc.codigo]
            self.assertEqual(nombre, loc.nombre_senamhi, loc.codigo)
        self.assertFalse(set(sin) & set(self.catalogo))
        self.assertEqual(sum(loc.codigo in sin for loc in self.pron.localidades), 0)
        self.assertEqual(self.crudo["sin_ubicar"], [])

    def test_punto_de_la_api_cerca_del_revisado(self):
        # el punto de SENAMHI frente al revisado: a menos de 10 km salvo cuatro (en vivo, 273 de 277); por
        # esos (Bagua Grande y Encañada, mal puestas en la API; Quimbiri, que la API pone en Villa
        # Kintiarina, a 44 km de Kimbiri) la tarea no usa el de la API
        km = {loc.codigo: semilla._km(loc.lat, loc.lon, self.catalogo[loc.codigo]["lat"], self.catalogo[loc.codigo]["lon"])
              for loc in self.pron.localidades if loc.codigo in self.catalogo}
        self.assertEqual(len(km), 114)
        self.assertEqual({c for c, d in km.items() if d > 10}, {"01-0118", "04-0337", "06-0321", "08-0376"})
        self.assertLess(max(d for c, d in km.items() if c != "08-0376"), 30)
        self.assertLess(km["08-0376"], 50)


class TestSemilla(unittest.TestCase):
    ESTACIONES = [
        ("000325", "AUGUSTO WEBERBAUER", "MAP", "Cajamarca", -7.1675, -78.49309),
        ("4726A7D4", "UNC CAJAMARCA", "EMA", "Cajamarca", -7.16747, -78.49307),
        ("000388", "SAN MIGUEL", "CO", "Cajamarca", -6.99684, -78.85308),
        ("000999", "SAN MIGUEL", "CO", "Cajamarca", -5.13, -78.99),        # la homónima de San Ignacio
        ("100015", "BAMBAMARCA", "CP", "Cajamarca", -6.67655, -78.51834),
        ("472680EE", "BAMBAMARCA M", "EMA", "Cajamarca", -6.67981, -78.52346),
        ("4727ABCD", "JAEN", "EMA", "Cajamarca", -5.70, -78.80),
        ("000111", "JAEN", "CP", "Cajamarca", -5.67664, -78.77416),
        ("000222", "MOQUEGUA", "CP", "Moquegua", -17.17875, -70.93269),
        ("000333", "MOYOBAMBA", "CO", "Amazonas", -6.0, -77.0),            # mismo nombre, otro departamento
    ]

    def _localidad(self, codigo, nombre):
        return sp.Localidad(dp=codigo[:2], localidad=codigo[3:], nombre_senamhi=nombre)

    def test_emparejar(self):
        locs = [self._localidad("06-0011", "CAJAMARCA - CAJAMARCA"),
                self._localidad("06-0320", "SAN MIGUEL DE PALLAQUES - CAJAMARCA"),
                self._localidad("06-0123", "BAMBAMARCA - CAJAMARCA"),
                self._localidad("06-0124", "JAEN - CAJAMARCA"),
                self._localidad("22-0059", "MOYOBAMBA - SAN MARTIN"),
                self._localidad("20-0003", "PIURA - PIURA"),
                self._localidad("18-0035", "MOQUEGUA - MOQUEGUA")]
        catalogo, sin, notas = semilla.emparejar(locs, self.ESTACIONES)
        self.assertEqual(catalogo["06-0011"], {"nombre_senamhi": "CAJAMARCA - CAJAMARCA", "lat": -7.1675,
                                               "lon": -78.49309,
                                               "ubicacion": "estación SENAMHI AUGUSTO WEBERBAUER (MAP)"})
        self.assertEqual((catalogo["06-0320"]["lat"], catalogo["06-0320"]["lon"]), (-6.99684, -78.85308))
        self.assertEqual(catalogo["06-0123"]["ubicacion"], "estación SENAMHI BAMBAMARCA (CP)")   # la convencional
        self.assertEqual(catalogo["06-0124"]["lat"], -5.67664)
        self.assertEqual(catalogo["20-0003"], {"nombre_senamhi": "PIURA - PIURA", "lat": -5.1945, "lon": -80.6328,
                                               "ubicacion": "ciudad (centro aproximado)"})
        self.assertEqual(sin, ["22-0059 MOYOBAMBA - SAN MARTIN"])   # la MOYOBAMBA de Amazonas no sirve
        self.assertEqual(notas, [])
        # dos convencionales homónimas en el mismo departamento: se avisa
        _, _, notas = semilla.emparejar(locs[3:4], self.ESTACIONES + [("000112", "JAEN", "CO", "Cajamarca", -5.6, -78.7)])
        self.assertEqual(len(notas), 1)
        self.assertIn("varias estaciones posibles", notas[0])

    def test_normalizar(self):
        self.assertEqual(semilla.normalizar("Chancay Baños"), "CHANCAY BANOS")
        self.assertEqual(semilla.normalizar("LIMA OESTE / CALLAO"), "LIMA OESTE CALLAO")
        self.assertEqual(semilla.normalizar("STA. RITA DE CASTILLA"), "STA RITA DE CASTILLA")

    def test_escribir_lo_lee_la_tarea(self):
        catalogo, sin, _ = semilla.emparejar([self._localidad("06-0011", "CAJAMARCA - CAJAMARCA"),
                                              self._localidad("06-0033", "CHOTA - CAJAMARCA")], self.ESTACIONES)
        with tempfile.TemporaryDirectory() as d:
            ruta = Path(d) / "catalogo.json"
            semilla.escribir(ruta, catalogo, sin)
            leido, avisos = tarea.cargar_catalogo(ruta)
            crudo = json.loads(ruta.read_text(encoding="utf-8"))
        self.assertEqual(set(leido), {"06-0011"})
        self.assertEqual(crudo["sin_ubicar"], ["06-0033 CHOTA - CAJAMARCA"])
        self.assertEqual(avisos, [])

    def test_dia_guardado(self):
        # una respuesta guardada se lee con su propio "hoy" (su primer día), aunque sea vieja
        self.assertEqual(semilla.dia_guardado(NACIONAL), HOY)
        antes = datetime.now(HORA_PERU).date()   # si no se entiende, hoy (por si la prueba cruza la medianoche)
        self.assertIn(semilla.dia_guardado(b"<html>"), {antes, datetime.now(HORA_PERU).date()})

    def test_main_con_json_guardado(self):
        consultas = []

        class Cursor:
            def __enter__(self):
                return self

            def __exit__(self, *exc):
                return False

            def execute(self, sql, params=None):
                consultas.append(sql)

            def fetchall(self):
                return TestSemilla.ESTACIONES

        conn = mock.MagicMock()
        conn.cursor.return_value = Cursor()

        @contextmanager
        def falso_conectar():
            yield conn

        with tempfile.TemporaryDirectory() as d:
            guardada, salida = Path(d) / "nacional.json", Path(d) / "catalogo.json"
            guardada.write_bytes(NACIONAL)
            with mock.patch.object(semilla, "conectar", falso_conectar), mock.patch.object(sp, "MIN_LOCALIDADES", 1), \
                    redirect_stdout(io.StringIO()) as impreso:
                self.assertEqual(semilla.main(["--json", str(guardada), "--salida", str(salida)]), 0)
            leido, avisos = tarea.cargar_catalogo(salida)
        self.assertEqual(consultas, [semilla.SQL_ESTACIONES])   # solo lee la BD
        self.assertIn("emisión 2026-12-17: 114 localidades, 10 estaciones M", impreso.getvalue())
        self.assertEqual(avisos, [])
        self.assertEqual(leido["06-0011"]["ubicacion"], "estación SENAMHI AUGUSTO WEBERBAUER (MAP)")
        self.assertEqual(leido["15-0001"]["ubicacion"], "ciudad (centro aproximado)")   # MANUAL
        self.assertNotIn("22-0059", leido)
        # la que queda sin resolver se imprime con el punto de SENAMHI, para revisarla a mano
        self.assertIn("  SIN RESOLVER 22-0059 MOYOBAMBA - SAN MARTIN (punto de SENAMHI, sin revisar: -6.03, -76.97)\n",
                      impreso.getvalue())


class _Cursor:
    def __init__(self, conn):
        self.conn, self.ultima, self.rowcount = conn, None, -1

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False

    def execute(self, sql, params=None):
        self.conn.registro.append((sql, params))
        self.ultima = sql
        self.rowcount = 7 if sql == tarea.SQL_PURGA else 1

    def executemany(self, sql, filas):
        filas = list(filas)
        self.conn.registro.append((sql, filas))
        self.rowcount = len(filas) - self.conn.viejas   # las que la guarda de emisión no dejó pasar

    def fetchone(self):
        assert self.ultima == tarea.SQL_HAY_TABLA, self.ultima
        return (self.conn.migrada,)


class _Conexion:
    def __init__(self, migrada=True, viejas=0):
        self.migrada, self.viejas, self.registro = migrada, viejas, []

    def cursor(self):
        return _Cursor(self)

    def params(self, sql):
        return [p for s, p in self.registro if s == sql]

    def sentencias(self):
        return [s for s, _ in self.registro]


def _catalogo(entradas):
    """Un catálogo temporal con esas entradas {codigo: (nombre, lat, lon)}."""
    d = tempfile.TemporaryDirectory()
    ruta = Path(d.name) / "catalogo.json"
    ruta.write_text(json.dumps({"generado": "2026-12-18", "localidades": {
        c: {"nombre_senamhi": n, "lat": lat, "lon": lon, "ubicacion": "estación SENAMHI X (CO)"}
        for c, (n, lat, lon) in entradas.items()}}), encoding="utf-8")
    return d, ruta


class TestTarea(unittest.TestCase):
    def setUp(self):
        logging.disable(logging.ERROR)   # la tarea avisa de las fallas simuladas
        self.addCleanup(logging.disable, logging.NOTSET)

    def correr(self, datos=NACIONAL, error=None, ahora=AHORA, migrada=True, catalogo=None, viejas=0, minimo=1,
               testigo=None):
        conn = _Conexion(migrada=migrada, viejas=viejas)

        @contextmanager
        def falso_conectar():
            yield conn

        def falso_pais(hoy):
            if error:
                raise error
            return sp.parsear(datos, hoy, testigo)

        self.excepcion = None
        with ExitStack() as parches:
            parches.enter_context(mock.patch.object(tarea, "conectar", falso_conectar))
            parches.enter_context(mock.patch.object(sp, "pronostico_pais", falso_pais))
            parches.enter_context(mock.patch.object(sp, "MIN_LOCALIDADES", minimo))   # la muestra trae 114
            if catalogo is not None:
                parches.enter_context(mock.patch.object(tarea, "CATALOGO", catalogo))
            try:
                devuelto = tarea.actualizar(ahora)
            except Exception as e:
                self.excepcion, devuelto = e, None
        [(servicio, datos_latido)] = conn.params(SQL_LATIDO)   # el latido se escribe siempre
        self.assertEqual(servicio, "pronostico")
        self.assertEqual(conn.sentencias()[0], tarea.SQL_HAY_TABLA)
        self.assertEqual(conn.sentencias()[-1], SQL_LATIDO)
        resumen = json.loads(datos_latido)
        if devuelto is not None:
            self.assertEqual(resumen, devuelto)
        return conn, resumen

    def test_corrida_normal(self):
        conn, resumen = self.correr()
        self.assertIsNone(self.excepcion)
        self.assertEqual(conn.sentencias(), [tarea.SQL_HAY_TABLA, tarea.SQL_CANDADO, tarea.SQL_PRONOSTICO,
                                             tarea.SQL_PURGA, SQL_LATIDO])
        [filas] = conn.params(tarea.SQL_PRONOSTICO)
        self.assertEqual(len(filas), 325)   # 97 localidades con 3 días y las 17 de Loreto con 2
        self.assertEqual(min(f["fecha"] for f in filas), HOY)
        caj = next(f for f in filas if f["codigo"] == "06-0011" and f["fecha"] == HOY)
        self.assertEqual(caj, {
            "codigo": "06-0011", "fecha": HOY, "dp": "06", "localidad": "0011", "nombre": "Cajamarca",
            "nombre_senamhi": "CAJAMARCA - CAJAMARCA", "departamento": "Cajamarca", "emision": EMISION,
            "icono_senamhi": "006", "tmax": 25, "tmin": 11,
            "texto": "Cielo con nubes dispersas variando a cielo nublado parcial durante el día con tendencia "
                     "a lluvia ligera.",
            "tipo": "lluvia", "posible": True, "por": "texto+icono", "lluvia_segura": False, "granizo": False,
            "intensidad": "ligera", "momento": None, "cielo": None, "lat": -7.1675, "lon": -78.49309,
            "ubicacion": "estación SENAMHI AUGUSTO WEBERBAUER (MAP)"})
        # todas las filas traen todas las columnas del INSERT
        columnas = set(re.findall(r"%\((\w+)\)s", tarea.SQL_PRONOSTICO))
        self.assertEqual(len(columnas), 23)
        self.assertTrue(all(set(f) == columnas for f in filas))
        # Puerto Maldonado: el ícono de tormenta (010) con un texto de solo lluvia
        pm = next(f for f in filas if f["codigo"] == "17-0027" and f["fecha"] == HOY)
        self.assertEqual((pm["departamento"], pm["tipo"], pm["posible"], pm["por"], pm["lluvia_segura"]),
                         ("Madre de Dios", "tormenta", True, "icono", True))
        # Loreto viene de la emisión del 16, pero va con la del país (como en la página vieja)
        self.assertEqual({f["emision"] for f in filas}, {EMISION})
        self.assertEqual(conn.params(tarea.SQL_PURGA), [(HOY,)])
        self.assertEqual(resumen["pais"]["2026-12-18"],
                         {"lluvia": 29, "posible": 32, "tormenta": 4, "nieve": 0, "sin_lluvia": 49})
        self.assertEqual(resumen["cajamarca"], {
            "2026-12-18": {"lluvia": 3, "posible": 10, "tormenta": 0, "nieve": 0, "sin_lluvia": 4},
            "2026-12-19": {"lluvia": 8, "posible": 8, "tormenta": 0, "nieve": 0, "sin_lluvia": 1},
            "2026-12-20": {"lluvia": 6, "posible": 11, "tormenta": 0, "nieve": 0, "sin_lluvia": 0}})
        self.assertEqual({k: resumen[k] for k in ("emision", "localidades", "filas", "escritas", "purgadas",
                                                   "problemas", "fallas", "avisos")},
                         {"emision": "2026-12-17", "localidades": 114, "filas": 325, "escritas": 325,
                          "purgadas": 7, "problemas": [], "fallas": [], "avisos": []})
        # con el catálogo real todas tienen punto (las 41 revisadas a mano el 19-12-2026 incluidas); el
        # latido tiene las claves de siempre
        self.assertEqual([f["codigo"] for f in filas if f["lat"] is None], [])
        self.assertEqual(resumen["sin_ubicacion"], [])
        chimbote = next(f for f in filas if f["codigo"] == "02-0006" and f["fecha"] == HOY)
        self.assertEqual((chimbote["nombre"], chimbote["departamento"], chimbote["lat"], chimbote["lon"],
                          chimbote["ubicacion"]), ("Chimbote", "Áncash", -9.0746, -78.5936, "ciudad (centro aproximado)"))
        self.assertEqual(set(resumen), {"emision", "localidades", "filas", "escritas", "purgadas", "sin_ubicacion",
                                        "problemas", "cajamarca", "pais", "fallas", "avisos"})

    def test_localidad_sin_punto_se_guarda_con_lat_null(self):
        # una localidad que el catálogo no ubica se guarda igual, con lat null (el punto de la API no está
        # revisado), y se lista en el latido: aquí, el catálogo real sin Chimbote
        crudo = json.loads(tarea.CATALOGO.read_text(encoding="utf-8"))
        del crudo["localidades"]["02-0006"]
        crudo["sin_ubicar"] = ["02-0006 CHIMBOTE - ANCASH"]
        with tempfile.TemporaryDirectory() as d:
            ruta = Path(d) / "catalogo.json"
            ruta.write_text(json.dumps(crudo, ensure_ascii=False), encoding="utf-8")
            conn, resumen = self.correr(catalogo=ruta)
        self.assertIsNone(self.excepcion)
        [filas] = conn.params(tarea.SQL_PRONOSTICO)
        self.assertEqual(len(filas), 325)
        sin_punto = [f for f in filas if f["lat"] is None]
        self.assertEqual({f["codigo"] for f in sin_punto}, {"02-0006"})
        self.assertEqual(len(sin_punto), 3)   # sus tres días
        self.assertTrue(all(f["lon"] is None and f["ubicacion"] is None for f in sin_punto))
        self.assertEqual([s.split(" ", 1)[0] for s in resumen["sin_ubicacion"]], ["02-0006"])
        chimbote = next(f for f in sin_punto if f["fecha"] == HOY)
        self.assertEqual((chimbote["nombre"], chimbote["departamento"]), ("Chimbote", "Áncash"))

    def test_pagina_caida_solo_latido_y_falla(self):
        conn, resumen = self.correr(error=TimeoutError("timed out"))
        self.assertIsInstance(self.excepcion, RuntimeError)
        self.assertIn("la API de pronóstico", str(self.excepcion))
        self.assertEqual(conn.params(tarea.SQL_PRONOSTICO), [])
        self.assertEqual(conn.params(tarea.SQL_PURGA), [])       # una fuente caída no borra nada
        self.assertEqual(resumen["fallas"], ["pagina"])
        self.assertEqual(resumen["avisos"], ["página: TimeoutError: timed out"])
        self.assertEqual((resumen["emision"], resumen["localidades"], resumen["filas"], resumen["cajamarca"]),
                         (None, None, 0, {}))

    def test_api_ilegible_es_falla(self):
        conn, resumen = self.correr(minimo=200)   # 114 zonas: menos de MIN_LOCALIDADES
        self.assertIsInstance(self.excepcion, RuntimeError)
        self.assertEqual(conn.params(tarea.SQL_PRONOSTICO), [])
        self.assertEqual(conn.params(tarea.SQL_PURGA), [])
        self.assertEqual(resumen["fallas"], ["pagina"])
        self.assertTrue(resumen["avisos"][0].startswith("página: ValueError: La API del pronóstico de SENAMHI "
                                                        "trae 114 zonas"), resumen["avisos"][0])

    def test_sin_dias_en_ninguna_zona_es_falla(self):
        # Con 3 días por emisión, al cuarto día sin emitir (el lunes de un fin de semana largo) la API ya
        # no trae ningún día: no hay nada que escribir y la corrida falla a propósito, con la pista.
        cuerpo = _cuerpo()
        for z in cuerpo["data"]:
            z["days"] = []
        conn, resumen = self.correr(datos=json.dumps(cuerpo), ahora=datetime(2026, 12, 21, 15, 0, tzinfo=timezone.utc))
        self.assertIsInstance(self.excepcion, RuntimeError)
        self.assertEqual(conn.params(tarea.SQL_PRONOSTICO), [])
        self.assertEqual(conn.params(tarea.SQL_PURGA), [])
        self.assertEqual(resumen["fallas"], ["pagina"])
        self.assertTrue(resumen["avisos"][0].endswith("en ninguna de sus 114 zonas: ¿SENAMHI no publicó?"),
                        resumen["avisos"][0])

    def test_sin_migracion(self):
        conn, resumen = self.correr(migrada=False)
        self.assertIsNone(self.excepcion)
        self.assertEqual(conn.sentencias(), [tarea.SQL_HAY_TABLA, SQL_LATIDO])
        self.assertEqual(resumen["fallas"], ["migracion"])
        self.assertEqual(resumen["avisos"], [tarea.AVISO_SIN_TABLA])
        self.assertIsNone(resumen["escritas"])

    def test_localidad_sin_catalogo_va_con_lat_null(self):
        d, ruta = _catalogo({"06-0011": ("CAJAMARCA - CAJAMARCA", -7.1675, -78.49309),
                             "06-0123": ("BAMBAMARCA - CAJAMARCA", -6.67655, 78.51834),      # lon sin el signo
                             "06-0124": ("JAEN - CAJAMARCA", -5.67664, -78.77416)})
        self.addCleanup(d.cleanup)
        conn, resumen = self.correr(catalogo=ruta)
        self.assertIsNone(self.excepcion)
        [filas] = conn.params(tarea.SQL_PRONOSTICO)
        self.assertEqual(len(filas), 325)
        por_codigo = {f["codigo"]: f for f in filas}
        self.assertEqual((por_codigo["06-0124"]["lat"], por_codigo["06-0124"]["ubicacion"]),
                         (-5.67664, "estación SENAMHI X (CO)"))
        # el punto del catálogo fuera del Perú no se usa, ni el de la API (sin revisar): lat null
        self.assertEqual((por_codigo["06-0123"]["lat"], por_codigo["06-0123"]["lon"], por_codigo["06-0123"]["ubicacion"]),
                         (None, None, None))
        self.assertEqual((por_codigo["22-0059"]["lat"], por_codigo["22-0059"]["ubicacion"]), (None, None))
        self.assertEqual(len(resumen["sin_ubicacion"]), 31)   # 112: 30 y "... y 82 más"
        self.assertEqual(resumen["sin_ubicacion"][-1], "... y 82 más")
        self.assertEqual(resumen["avisos"], ["catálogo: 06-0123 fuera del Perú (-6.67655, 78.51834): queda sin ubicar"])

    def test_catalogo_ilegible_no_escribe_nada(self):
        # sin catálogo las filas irían con lat/lon null y el upsert (la misma emisión se reescribe)
        # borraría los puntos guardados: solo latido y la tarea falla
        with tempfile.TemporaryDirectory() as d:
            ruta = Path(d) / "roto.json"
            ruta.write_text('{"localidades": {"06-0011": {"lat": -7.1675,}}}', encoding="utf-8")   # coma de más
            conn, resumen = self.correr(catalogo=ruta)
        self.assertIsInstance(self.excepcion, RuntimeError)
        self.assertIn("catálogo de localidades", str(self.excepcion))
        self.assertEqual(conn.sentencias(), [tarea.SQL_HAY_TABLA, tarea.SQL_CANDADO, SQL_LATIDO])
        self.assertEqual(resumen["fallas"], ["catalogo"])
        self.assertTrue(resumen["avisos"][0].startswith("catálogo: JSONDecodeError"))
        self.assertEqual((resumen["emision"], resumen["filas"], resumen["escritas"], resumen["purgadas"],
                          resumen["sin_ubicacion"]), ("2026-12-17", 0, None, None, []))

    def test_nombre_distinto_al_del_catalogo(self):
        d, ruta = _catalogo({"06-0011": ("CAJAMARCA NORTE - CAJAMARCA", -7.1675, -78.49309)})
        self.addCleanup(d.cleanup)
        conn, resumen = self.correr(catalogo=ruta)
        [filas] = conn.params(tarea.SQL_PRONOSTICO)
        self.assertEqual(next(f for f in filas if f["codigo"] == "06-0011")["lat"], -7.1675)
        self.assertEqual(resumen["avisos"], ["catálogo: 06-0011 ahora es 'CAJAMARCA - CAJAMARCA' (el catálogo "
                                             "dice 'CAJAMARCA NORTE - CAJAMARCA'): revisar el punto"])

    def test_purga_con_la_fecha_de_lima(self):
        # 04:30Z del 19-12 son las 23:30 del 18 en Lima: hoy es el 18 y van los tres días
        conn, resumen = self.correr(ahora=datetime(2026, 12, 19, 4, 30, tzinfo=timezone.utc))
        self.assertEqual(conn.params(tarea.SQL_PURGA), [(HOY,)])
        self.assertEqual(resumen["filas"], 325)
        # 05:30Z son las 00:30 del 19: si la API todavía trae el 18, ya no se guarda
        conn, resumen = self.correr(ahora=datetime(2026, 12, 19, 5, 30, tzinfo=timezone.utc))
        self.assertEqual(conn.params(tarea.SQL_PURGA), [(date(2026, 12, 19),)])
        self.assertEqual(resumen["filas"], 211)
        self.assertEqual(sorted(resumen["pais"]), ["2026-12-19", "2026-12-20"])

    def test_emision_mas_vieja_no_pisa(self):
        self.assertTrue(tarea.SQL_PRONOSTICO.endswith("where excluded.emision >= pronostico_localidad.emision"))
        self.assertIn("on conflict (codigo, fecha) do update set", tarea.SQL_PRONOSTICO)
        self.assertIn("ts_captura = now()", tarea.SQL_PRONOSTICO)
        self.assertEqual(tarea.SQL_PURGA, "delete from pronostico_localidad where fecha < %s")
        self.assertEqual(tarea.SQL_CANDADO, "select pg_advisory_xact_lock(hashtext('pronostico'))")
        self.assertEqual(tarea.SQL_HAY_TABLA, "select to_regclass('public.pronostico_localidad') is not null")
        # la BD ya tenía una emisión más nueva para 11 filas: el latido cuenta solo las escritas
        _, resumen = self.correr(viejas=11)
        self.assertEqual((resumen["filas"], resumen["escritas"]), (325, 314))

    def test_emision_atrasada_es_aviso(self):
        # Una emisión de 5 días (hipotética: hasta hoy siempre fueron 3) el miércoles 23-12, y SENAMHI no
        # vuelve a emitir: el domingo 27 la API trae solo el 27 y el 28 (ya descartó los pasados).
        e = date(2026, 12, 23)
        testigo = sp.Testigo("0011", e, 5)
        datos = json.dumps(_con_horizonte(e, 5, date(2026, 12, 27)), ensure_ascii=False)
        conn, resumen = self.correr(datos=datos, ahora=datetime(2026, 12, 27, 15, 0, tzinfo=timezone.utc),
                                    testigo=testigo)
        self.assertIsNone(self.excepcion)
        self.assertEqual((resumen["emision"], resumen["fallas"], resumen["filas"]), ("2026-12-23", [], 228))
        self.assertEqual(resumen["avisos"], ["SENAMHI no publica un pronóstico nuevo desde el 2026-12-23"])
        self.assertEqual(sorted(resumen["pais"]), ["2026-12-27", "2026-12-28"])
        self.assertEqual(conn.params(tarea.SQL_PURGA), [(date(2026, 12, 27),)])
        # el sábado 26 todavía no avisa (3 días)
        datos = json.dumps(_con_horizonte(e, 5, date(2026, 12, 26)), ensure_ascii=False)
        _, resumen = self.correr(datos=datos, ahora=datetime(2026, 12, 26, 15, 0, tzinfo=timezone.utc),
                                 testigo=testigo)
        self.assertEqual((resumen["emision"], resumen["filas"], resumen["avisos"]), ("2026-12-23", 342, []))


if __name__ == "__main__":
    unittest.main()
