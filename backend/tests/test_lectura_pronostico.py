"""
Lectura del pronóstico de SENAMHI por localidad (backend/ingesta/lectura_pronostico.py): los
casos de la referencia verificada, los conteos reales de la emisión del 17-12-2026 (leída de la
API del observatorio) y los nombres legibles. Sin red: solo librería estándar.
"""
import unittest
from collections import Counter
from datetime import date
from pathlib import Path
from unittest import mock

from backend.connectors import senamhi_pronostico as sp
from backend.ingesta.lectura_pronostico import clasificar, intensidad, nombre_legible, plano

MUESTRAS = Path(__file__).parent / "muestras"
# Respuesta de la API del 18-12-2026 (19:09, hora de Perú) con 114 de las 277 zonas, sin otros
# cambios: todas las de Cajamarca (ver test_pronostico.py).
NACIONAL = MUESTRAS / "senamhi_api_pronostico_nacional_20261218.json"

# (ícono, texto) -> (tipo, posible, por, lluvia_segura, granizo, intensidad, momento, cielo).
# Los 13 casos de la referencia, con el resultado que imprimió.
CASOS = [
    ("009", "Cielo nublado parcial variando a cielo nublado y cielo cubierto durante el día con lluvia.",
     ("lluvia", False, "texto+icono", False, False, None, None, None)),
    ("003", "Cielo nublado parcial con tendencia a cielo nublado y lluvia ligera al atardecer.",
     ("lluvia", True, "texto", False, False, "ligera", "al atardecer", None)),
    ("", "Cielo nublado con tendencia a cielo nublado parcial por la tarde ; lluvia.",
     ("lluvia", False, "texto", False, False, None, None, None)),
    ("", "Cielo cubierto con lluvia con tendencia a tormenta",
     ("tormenta", True, "texto", True, False, None, None, None)),
    ("011", "Cielo nublado variando a cielo cubierto con lluvia.",
     ("tormenta", True, "icono", True, False, None, None, None)),
    ("008", "Cielo nublado parcial variando a cielo nublado durante el día.",
     ("lluvia", True, "icono", False, False, None, None, None)),
    ("029", "Cielo nublado parcial con viento moderado.",
     ("sin_lluvia", False, "texto", False, False, None, None, "parcial")),
    ("", "Al atardecer viento fuerte con lluvia ligera en la noche.",
     ("lluvia", False, "texto", False, False, "ligera", "en la noche", None)),
    ("017", "Cielo nublado con tendencia a heladas por la noche y granizo pequeño",
     ("nieve", True, "texto+icono", False, True, None, "en la noche", None)),
    ("", "Cielo cubierto con lluvia y nieve.",
     ("nieve", False, "texto", False, False, None, None, None)),
    ("", "Cielo cubierto con tormenta y chubasco en las primeras horas de la mañana.",
     ("tormenta", False, "texto", True, False, None, "temprano en la mañana", None)),
    ("", "Cielo despejado sin lluvias.",
     ("sin_lluvia", False, "texto", False, False, None, None, "despejado")),
    ("021", "Cielo despejado durante el día.",
     ("sin_lluvia", False, "texto", False, False, None, None, "despejado")),
]
CAMPOS = ("tipo", "posible", "por", "lluvia_segura", "granizo", "intensidad", "momento", "cielo")


def _categoria(r: dict) -> str:
    return r["tipo"] + ("_posible" if r["posible"] else "")


class TestClasificar(unittest.TestCase):
    def test_casos_de_la_referencia(self):
        for icono, texto, esperado in CASOS:
            r = clasificar(icono, texto)
            self.assertEqual(tuple(r[c] for c in CAMPOS), esperado, (icono, texto))
            self.assertEqual(set(r), set(CAMPOS))

    def test_durante_el_dia_no_es_momento(self):
        # Cajamarca, 23-09: "Lluvia", no "Lluvia durante el día"
        r = clasificar("009", "Cielo nublado parcial variando a cielo nublado y cielo cubierto durante el día con lluvia.")
        self.assertIsNone(r["momento"])

    def test_texto_con_entidades_y_vacio(self):
        self.assertEqual(clasificar("008", "Cielo nublado por la ma&ntilde;ana con lluvia")["momento"], "en la mañana")
        self.assertEqual(clasificar(None, None)["tipo"], "sin_lluvia")
        self.assertEqual(clasificar("004", "")["cielo"], "nublado")

    def test_intensidad_por_el_adjetivo_pegado(self):
        self.assertEqual(intensidad(plano("con lluvia de moderada a fuerte y lluvias fuertes")), "fuerte")
        self.assertEqual(intensidad(plano("con chubascos moderados")), "moderada")
        self.assertEqual(intensidad(plano("con viento moderado y lluvia")), None)
        self.assertEqual(intensidad(plano("con lloviznas")), "ligera")


class TestConteosReales(unittest.TestCase):
    """
    Emisión del jueves 17-12-2026, leída de la API el 18. Cajamarca el 18-12 revisada a mano (los
    17 textos): llueve en Chota, Contumazá y Granja Porcón; no en Celendín, Chirinos, Jaén y San
    Ignacio; las otras 10, "con tendencia a lluvia".
    """

    @classmethod
    def setUpClass(cls):
        with mock.patch.object(sp, "MIN_LOCALIDADES", 1):   # la muestra trae 114 de las 277 zonas
            cls.pron = sp.parsear(NACIONAL.read_bytes(), date(2026, 12, 18))

    def _conteo(self, dia: date, dp: str | None = None) -> dict:
        return dict(Counter(_categoria(clasificar(d.icono, d.texto))
                            for loc in self.pron.localidades if dp is None or loc.dp == dp
                            for d in loc.dias if d.fecha == dia))

    def _dia(self, codigo: str, dia: date) -> sp.Dia:
        return next(d for loc in self.pron.localidades if loc.codigo == codigo for d in loc.dias if d.fecha == dia)

    def test_cajamarca(self):
        self.assertEqual(self._conteo(date(2026, 12, 18), "06"), {"lluvia": 3, "lluvia_posible": 10, "sin_lluvia": 4})
        self.assertEqual(self._conteo(date(2026, 12, 19), "06"), {"lluvia": 8, "lluvia_posible": 8, "sin_lluvia": 1})
        self.assertEqual(self._conteo(date(2026, 12, 20), "06"), {"lluvia": 6, "lluvia_posible": 11})

    def test_muestra(self):
        # las 114 zonas de la muestra (el país entero, ese día: 68 / 73 / 4 tormenta posible / 132)
        self.assertEqual(self._conteo(date(2026, 12, 18)),
                         {"lluvia": 29, "lluvia_posible": 32, "tormenta_posible": 4, "sin_lluvia": 49})

    def test_icono_de_tormenta_con_texto_de_lluvia(self):
        d = self._dia("17-0027", date(2026, 12, 18))   # Puerto Maldonado
        self.assertEqual((d.icono, d.texto), ("010", "Cielo cubierto variando a cielo nublado durante el día con lluvia."))
        r = clasificar(d.icono, d.texto)
        self.assertEqual((r["tipo"], r["posible"], r["por"], r["lluvia_segura"]), ("tormenta", True, "icono", True))

    def test_icono_de_lluvia_con_texto_seco(self):
        d = self._dia("16-0058", date(2026, 12, 18))   # Caballococha
        self.assertEqual((d.icono, d.texto), ("006", "Cielo nublado variando a cielo nublado parcial durante el día."))
        r = clasificar(d.icono, d.texto)
        self.assertEqual((r["tipo"], r["posible"], r["por"]), ("lluvia", True, "icono"))

    def test_icono_021_no_suma_ni_quita(self):
        # el 021 (no está en la leyenda vieja) va con "incremento de temperatura diurna": manda el texto
        abancay = self._dia("03-0031", date(2026, 12, 18))
        self.assertEqual(abancay.icono, "021")
        r = clasificar(abancay.icono, abancay.texto)
        self.assertEqual((r["tipo"], r["posible"], r["por"], r["intensidad"], r["momento"]),
                         ("lluvia", True, "texto", "ligera", "al atardecer"))
        self.assertEqual(r, clasificar(None, abancay.texto))
        pauza = self._dia("05-0235", date(2026, 12, 18))
        self.assertEqual((pauza.icono, pauza.texto), ("021", "Cielo despejado durante el día con incremento de "
                                                             "temperatura diurna."))
        r = clasificar(pauza.icono, pauza.texto)
        self.assertEqual((r["tipo"], r["cielo"], r["por"]), ("sin_lluvia", "despejado", "texto"))


class TestNombreLegible(unittest.TestCase):
    def test_nombres(self):
        casos = {
            "SAN MIGUEL DE PALLAQUES - CAJAMARCA": "San Miguel de Pallaques",
            "LIMA OESTE / CALLAO - LIMA": "Lima Oeste / Callao",
            "CHANCAY BAÑOS - CAJAMARCA": "Chancay Baños",
            "CONTUMAZÁ - CAJAMARCA": "Contumazá",
            "CAJAMARCA - CAJAMARCA": "Cajamarca",
            "STA. ROSA DE OCOPA - JUNIN": "Sta. Rosa de Ocopa",
            "YAURI-ESPINAR - CUSCO": "Yauri-Espinar",
            "LA UNION - HUANUCO": "La Union",          # la primera palabra siempre con mayúscula
            "PUERTO MALDONADO - MADRE DE DIOS": "Puerto Maldonado",
            "SAN VICENTE DE CA&Ntilde;ETE - LIMA": "San Vicente de Cañete",
            # como los arma el conector con la API (zoneName con tildes)
            "MAZÁN - LORETO": "Mazán",
            "HIDROELÉCTRICA - CUSCO": "Hidroeléctrica",
            "STA. RITA DE CASTILLA - LORETO": "Sta. Rita de Castilla",
        }
        for senamhi, legible in casos.items():
            self.assertEqual(nombre_legible(senamhi), legible, senamhi)


if __name__ == "__main__":
    unittest.main()
