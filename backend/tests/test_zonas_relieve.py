"""
Zonas estimadas con el relieve (backend/mapas/zonas_relieve.py) y su cargador
(backend/mapas/cargar_cauces_zonas.py). Sin red ni psycopg.

Las pruebas del cálculo (HAND sobre un relieve sintético chico, conexión al río, umbrales, polígonos,
georreferencia de la tesela, cadena de piezas con islas, tramos de TRAMOS, que los de _indice.json salgan
de las copias del trazo y unión de varios tramos) necesitan numpy, scipy, shapely y pyproj
(backend/requirements-relieve.txt): si falta alguna se saltan; el cálculo completo sobre una tesela
GeoTIFF sintética necesita además tifffile. Las del cargador son solo librería estándar y corren siempre.
"""
import io
import json
import logging
import math
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest import mock

from backend.mapas import cargar_cauces_zonas as cz

try:
    import numpy as np
    import pyproj  # noqa: F401 - solo para saber si está
    import scipy  # noqa: F401
    import shapely  # noqa: F401
    from backend.mapas import zonas_relieve as zr
    FALTA = None
except ImportError as e:   # numpy, scipy, shapely o pyproj: el módulo los importa al usarlos
    np = None
    zr = None
    FALTA = str(e)
try:
    import tifffile
except ImportError:
    tifffile = None


# =============================================================================== cálculo (HAND)
@unittest.skipUnless(FALTA is None, f"faltan librerías del relieve: {FALTA}")
class TestTeselas(unittest.TestCase):
    def test_nombre_de_la_tesela(self):
        # la esquina es floor(lat), floor(lon): Cajamarca (-7.15, -78.5) cae en S08_W079; Tumbes (-3.57, -80.45) en S04_W081
        self.assertEqual(zr.nombre_tesela(-7.15, -78.5), "Copernicus_DSM_COG_10_S08_00_W079_00_DEM")
        self.assertEqual(zr.nombre_tesela(-6.5, -78.5), "Copernicus_DSM_COG_10_S07_00_W079_00_DEM")
        self.assertEqual(zr.nombre_tesela(-3.57, -80.45), "Copernicus_DSM_COG_10_S04_00_W081_00_DEM")
        self.assertEqual(zr.nombre_tesela(0.2, -75.2), "Copernicus_DSM_COG_10_N00_00_W076_00_DEM")
        self.assertEqual(zr.teselas_para(-7.2, -6.9, -79.1, -78.9),
                         ["Copernicus_DSM_COG_10_S08_00_W080_00_DEM", "Copernicus_DSM_COG_10_S08_00_W079_00_DEM",
                          "Copernicus_DSM_COG_10_S07_00_W080_00_DEM", "Copernicus_DSM_COG_10_S07_00_W079_00_DEM"])
        self.assertTrue(zr.URL_TESELA.format(n="X").startswith("https://copernicus-dem-30m.s3.amazonaws.com/X/X.tif"))

    def test_georreferencia_punto_y_area(self):
        datos = np.arange(12, dtype=np.float32).reshape(3, 4)
        # etiquetas como las de la tesela real S07_W079: tiepoint (0,0) -> (-79, -6), 1 arcosegundo, PixelIsPoint (clave 1025 = 2)
        claves = (1, 1, 0, 3, 1024, 0, 1, 2, 1025, 0, 1, 2, 2048, 0, 1, 4326)
        paso = 1 / 3600
        t = zr.tesela_desde_etiquetas(datos, (0, 0, 0, -79.0, -6.0, 0), (paso, paso, 0), claves)
        self.assertEqual((t.lon0, t.lat0, t.paso), (-79.0, -6.0, paso))
        # PixelIsArea: el centro queda medio píxel adentro
        claves_area = (1, 1, 0, 3, 1024, 0, 1, 2, 1025, 0, 1, 1, 2048, 0, 1, 4326)
        ta = zr.tesela_desde_etiquetas(datos, (0, 0, 0, -79.0, -6.0, 0), (paso, paso, 0), claves_area)
        self.assertAlmostEqual(ta.lon0, -79.0 + paso / 2)
        self.assertAlmostEqual(ta.lat0, -6.0 - paso / 2)
        with self.assertRaises(ValueError):
            zr.tesela_desde_etiquetas(datos, (0, 0, 0, -79.0, -6.0, 0), (paso, paso, 0), (1, 1, 0, 1, 2048, 0, 1, 32718))

    def test_muestreo_bilineal_y_fuera_de_tesela(self):
        paso = 0.01
        datos = np.array([[0, 10, 20], [100, 110, 120], [200, 210, 220]], dtype=np.float32)
        t = zr.Tesela(datos=datos, lon0=-79.0, lat0=-6.0, paso=paso)
        lats = np.array([-6.0, -6.01, -6.005, -6.5])
        lons = np.array([-79.0, -78.98, -78.995, -79.0])
        v = zr.muestrear([t], lats, lons)
        self.assertAlmostEqual(float(v[0]), 0.0)
        self.assertAlmostEqual(float(v[1]), 120.0)
        self.assertAlmostEqual(float(v[2]), 55.0, places=4)   # entre las cuatro celdas centrales
        self.assertTrue(np.isnan(v[3]))                        # fuera de la tesela


def _valle(ny=40, nx=61, pendiente_rio=0.001, pendiente_ladera=0.5, celda=30.0):
    """
    Relieve sintético: un valle en V con el río por la columna del medio (nx // 2), que baja de norte a
    sur, y laderas que suben pendiente_ladera metros por cada metro de distancia al río. HAND esperado
    en cada celda = distancia al río * pendiente_ladera (las laderas drenan derecho al río).
    """
    filas, cols = np.mgrid[0:ny, 0:nx]
    centro = nx // 2
    cota_rio = 100.0 - filas * celda * pendiente_rio
    dem = cota_rio + np.abs(cols - centro) * celda * pendiente_ladera
    rio = cols == centro
    orden = [(f, centro) for f in range(ny)]
    return dem.astype(np.float64), rio, orden


@unittest.skipUnless(FALTA is None, f"faltan librerías del relieve: {FALTA}")
class TestHand(unittest.TestCase):
    def _hand(self, dem, rio, orden, valido=None):
        valido = np.ones(dem.shape, dtype=bool) if valido is None else valido
        cota = zr.cota_del_rio(dem, rio, orden)
        quemado = dem.copy()
        quemado[rio] = cota[rio] - zr.QUEMA_M
        borde = valido & ~zr._erosionar(valido)
        relleno = zr.rellenar(quemado, rio | borde, valido)
        destino = zr.direccion_d8(relleno, 30.0)
        drena = zr.drenaje(destino, rio)
        return cota, relleno, destino, drena, zr.hand(dem, cota, drena)

    def test_hand_en_un_valle_en_v(self):
        dem, rio, orden = _valle()
        cota, relleno, destino, drena, h = self._hand(dem, rio, orden)
        # la cota del río es la del propio cauce (el mínimo 3x3 toma la celda de aguas abajo, 3 cm más baja) y baja aguas abajo
        self.assertTrue(np.allclose(cota[rio], dem[rio], atol=0.05))
        self.assertTrue(np.all(np.diff(cota[:, 30]) <= 0))
        # todas las celdas drenan a alguna celda del río y la celda del río a sí misma
        self.assertTrue((drena >= 0).all())
        self.assertEqual(int(drena[10, 30]), 10 * 61 + 30)
        # HAND = altura sobre el río: 0 en el cauce, 15 m a una celda (0.5 m/m * 30 m), 150 m a diez celdas
        self.assertAlmostEqual(float(h[10, 30]), 0.0, delta=0.05)
        self.assertAlmostEqual(float(h[10, 31]), 15.0, delta=0.05)
        self.assertAlmostEqual(float(h[25, 20]), 150.0, delta=0.2)
        # el relleno no toca un relieve sin depresiones (salvo el epsilon)
        self.assertTrue(np.allclose(relleno[~rio], dem[~rio], atol=0.1))

    def test_depresion_rellena_y_hand_de_la_celda_baja(self):
        dem, rio, orden = _valle()
        dem[20, 40] -= 30.0           # un hoyo de 30 m en la ladera: sin relleno sería un sumidero
        cota, relleno, destino, drena, h = self._hand(dem, rio, orden)
        # se rellena hasta su punto de desagüe más bajo: la celda vecina del lado del río (15 m más abajo que el borde)
        self.assertAlmostEqual(float(relleno[20, 40]), float(dem[20, 39]), delta=0.1)
        self.assertTrue(rio.ravel()[int(drena[20, 40])])                           # igual drena al río
        self.assertAlmostEqual(float(h[20, 40]), 10 * 15.0 - 30.0, delta=0.2)    # su altura real sobre el río

    def test_puente_sobre_el_rio_no_sube_la_cota(self):
        dem, rio, orden = _valle()
        dem[20, 30] += 12.0            # un puente (modelo de superficie) sobre el cauce
        cota = zr.cota_del_rio(dem, rio, orden)
        self.assertLess(float(cota[20, 30]), float(dem[20, 30]) - 10.0)
        self.assertTrue(np.all(np.diff(cota[:, 30]) <= 0))   # sigue monótona aguas abajo

    def test_zona_por_umbral_y_conexion_al_rio(self):
        # valle ancho y bajo: laderas de 0,9 m por celda; a 2 m llegan 2 celdas por lado (1,8 m), a 3 m llegan 3 (2,7 m)
        dem, rio, orden = _valle(pendiente_ladera=0.9 / 30.0)
        # una hondonada baja (HAND < 2) separada del río por una loma de 10 m: no debe entrar
        dem[15:25, 50:56] = dem[15:25, 30:31] + 0.5
        dem[15:25, 49] += 10.0
        dem[14, 49:57] += 10.0
        dem[25, 49:57] += 10.0
        dem[15:25, 56] += 10.0
        cota, relleno, destino, drena, h = self._hand(dem, rio, orden)
        from scipy.ndimage import distance_transform_edt
        dist = distance_transform_edt(~rio) * 30.0
        valido = np.ones(dem.shape, dtype=bool)
        z2 = zr.zona(h, dist, rio, 2.0, valido)
        z3 = zr.zona(h, dist, rio, 3.0, valido)
        self.assertTrue(z2[20, 30] and z2[20, 32] and not z2[20, 33])
        self.assertTrue(z3[20, 33] and not z3[20, 34])
        self.assertTrue((z3 | ~z2).all())                      # la de 3 m contiene a la de 2 m
        self.assertFalse(z2[20, 52])                           # la hondonada aislada queda fuera
        self.assertFalse(z3[20, 52])
        # lejos del río (más de DIST_MAX_M) no hay zona aunque sea bajo
        dem2 = np.full((20, 120), 100.0)
        rio2 = np.zeros_like(dem2, dtype=bool)
        rio2[:, 0] = True
        h2 = np.zeros_like(dem2)
        dist2 = distance_transform_edt(~rio2) * 30.0
        zl = zr.zona(h2, dist2, rio2, 2.0, np.ones_like(rio2))
        self.assertTrue(zl[10, 40] and not zl[10, 60])

    def test_poligonos_y_control_de_calidad(self):
        import shapely
        malla = zr.Malla(epsg=32717, x0=600000.0, y1=9200000.0, nx=20, ny=10)
        m = np.zeros((10, 20), dtype=bool)
        m[3:7, 2:12] = True
        poli = zr.poligonizar(m, malla, suavizar_m=0, simplificar_m=1.0)
        self.assertEqual(poli.geom_type, "MultiPolygon")
        self.assertAlmostEqual(poli.area, 4 * 10 * 900.0, delta=1.0)
        suave = zr.poligonizar(m, malla)
        self.assertAlmostEqual(suave.area, 4 * 10 * 900.0, delta=0.08 * 40 * 900)   # las esquinas se redondean
        wgs = zr.a_wgs84(suave, 32717)
        x, y = wgs.geoms[0].exterior.coords[0]
        self.assertTrue(-82 < x < -68 and -19 < y < 1)
        self.assertEqual(round(x, 5), x)
        self.assertEqual(zr.poligonizar(np.zeros((10, 20), dtype=bool), malla).is_empty, True)
        # control de calidad: zona grande = descartado; zona que no toca el cauce = descartado
        r = zr.Resultado(rio_ana="x", centro=(-7.0, -79.0), etiqueta="e", corredor_km2=100.0)
        r.zonas = [zr.ZonaCalculada("bajo_2m", 2, 2.0, 30.0, True, shapely.MultiPolygon()),
                   zr.ZonaCalculada("bajo_3m", 3, 3.0, 40.0, True, shapely.MultiPolygon())]
        self.assertIn("30%", zr.controlar(r).descartado)
        r.descartado, r.zonas[0].area_km2 = None, 10.0
        self.assertIsNone(zr.controlar(r).descartado)
        r.zonas[1].toca_cauce = False
        self.assertIn("no toca", zr.controlar(r).descartado)

    def test_tramo_util_centrado_y_encadenado(self):
        import shapely
        # dos piezas que no se tocan (hueco de 100 m): se encadenan; el tramo de 20 km se centra en el punto pedido
        a = [(0.0, 0.0), (10000.0, 0.0)]
        b = [(10100.0, 0.0), (40000.0, 0.0)]
        tramo, todo = zr.tramo_util([a, b], (25000.0, 500.0), 20000.0)
        self.assertAlmostEqual(tramo.length, 20000.0, delta=1.0)
        self.assertAlmostEqual(tramo.bounds[0], 15000.0, delta=1.0)
        self.assertAlmostEqual(tramo.bounds[2], 35000.0, delta=1.0)
        self.assertEqual(todo.geom_type, "MultiLineString")
        # centro cerca de un extremo: la ventana se corre para no acortar el tramo
        tramo2, _ = zr.tramo_util([a, b], (1000.0, 0.0), 20000.0)
        self.assertAlmostEqual(tramo2.length, 20000.0, delta=1.0)
        self.assertAlmostEqual(tramo2.bounds[0], 0.0, delta=1.0)
        # río más corto que el tramo: se usa entero
        tramo3, _ = zr.tramo_util([a], (5000.0, 0.0), 60000.0)
        self.assertAlmostEqual(tramo3.length, 10000.0, delta=1.0)
        # rasterizar una línea deja celdas conectadas (D8) y en orden
        malla = zr.Malla(epsg=32717, x0=0.0, y1=3000.0, nx=100, ny=100)
        mascara, orden = zr.rasterizar_lineas(shapely.LineString([(15, 2985), (2985, 15)]), malla)
        self.assertEqual(orden[0], (0, 0))
        self.assertEqual(orden[-1], (99, 99))
        self.assertTrue(all(max(abs(f2 - f1), abs(c2 - c1)) <= 1 for (f1, c1), (f2, c2) in zip(orden, orden[1:])))
        self.assertEqual(int(mascara.sum()), len(orden))

    def test_encadenar_no_vuelve_por_el_otro_brazo_de_una_isla(self):
        import shapely
        # río de oeste a este con una isla entre B (10 km) y C (11 km): el brazo de arriba (1,28 km) es más
        # largo que el de abajo (1,08 km) y este más largo que la pieza que sigue a C (0,5 km), como en el
        # Huatanay de la Carta Nacional. Antes la cadena volvía a B por el brazo de abajo y se cortaba ahí.
        oeste = shapely.LineString([(0, 0), (10000, 0)])
        arriba = shapely.LineString([(10000, 0), (10500, 400), (11000, 0)])
        abajo = shapely.LineString([(11000, 0), (10500, -200), (10000, 0)])       # dibujado al revés
        corta = shapely.LineString([(11000, 0), (11500, 0)])
        este = shapely.LineString([(11500, 0), (20000, 0)])
        piezas = [oeste, arriba, abajo, corta, este]
        esperado = 10000 + arriba.length + 500 + 8500
        cadena = zr.encadenar(piezas, oeste)
        self.assertAlmostEqual(cadena.length, esperado, delta=1.0)
        self.assertEqual((cadena.coords[0], cadena.coords[-1]), ((0.0, 0.0), (20000.0, 0.0)))
        self.assertAlmostEqual(zr.encadenar(piezas, este).length, esperado, delta=1.0)        # desde la otra punta
        self.assertAlmostEqual(zr.encadenar(piezas, corta).length, esperado, delta=1.0)       # desde el medio
        # una isla chica (extremos a menos de TOL_UNION_M): la pieza que sigue se alcanza por la tolerancia y
        # la cadena salta la isla en línea recta, como antes
        b1 = shapely.LineString([(20000, 0), (20070, 50), (20140, 0)])
        b2 = shapely.LineString([(20000, 0), (20070, -30), (20140, 0)])
        mas = shapely.LineString([(20140, 0), (30000, 0)])
        cadena = zr.encadenar(piezas + [b1, b2, mas], oeste)
        self.assertEqual(cadena.coords[-1], (30000.0, 0.0))
        self.assertAlmostEqual(cadena.length, esperado + 10000, delta=1.0)
        # una rama que no vuelve a la cadena se sigue si es la más larga, como siempre
        rama = shapely.LineString([(20000, 0), (20000, 12000)])
        self.assertEqual(zr.encadenar(piezas + [rama], oeste).coords[-1], (20000.0, 12000.0))

    def test_salida_geojson_y_metodo(self):
        import shapely
        r = zr.Resultado(rio_ana="rimac", centro=(-12.02, -76.93), etiqueta="la ciudad de Lima", tramo_km=60.0,
                         corredor_km2=300.0, teselas=["T"], segundos=12.0)
        g = shapely.MultiPolygon([shapely.box(-76.9, -12.0, -76.89, -11.99)])
        r.zonas = [zr.ZonaCalculada("bajo_2m", 2, 2.0, 1.5, True, g), zr.ZonaCalculada("bajo_3m", 3, 3.0, 2.5, True, g)]
        fc = zr.coleccion(r)
        p = fc["features"][0]["properties"]
        self.assertEqual(p["clave"], "rimac:relieve:2")
        self.assertEqual(p["subtipo"], "bajo_2m")
        self.assertTrue(p["metodo"].startswith("HAND sobre Copernicus GLO-30, umbral ~2 m / ~3 m, tramo de 60 km alrededor de la ciudad de Lima"))
        self.assertIn("Copernicus", p["atribucion"])
        self.assertIn("no es un mapa oficial", p["nota"])
        self.assertEqual(fc["features"][0]["geometry"]["type"], "MultiPolygon")
        # lo que escribe el pipeline lo acepta el cargador tal cual
        filas = cz.validar("rimac", fc)
        self.assertEqual([f["subtipo"] for f in filas], ["bajo_2m", "bajo_3m"])
        with tempfile.TemporaryDirectory() as d:
            zr.anotar_indice(Path(d), r)
            r2 = zr.Resultado(rio_ana="napo", centro=(0.0, 0.0), etiqueta="", descartado="selva baja")
            zr.anotar_indice(Path(d), r2)
            indice = json.loads((Path(d) / zr.INDICE).read_text(encoding="utf-8"))
            self.assertEqual(indice["rimac"]["estado"], "hecho")
            self.assertEqual(indice["napo"], indice["napo"] | {"estado": "descartado", "motivo": "selva baja"})
            self.assertNotIn("tramos", indice["rimac"])            # un solo tramo: la entrada de siempre
            self.assertNotIn("tramos", fc)
            self.assertNotIn(b"\r\n", (Path(d) / zr.INDICE).read_bytes())   # igual en Windows que en Linux


# =============================================================================== varios tramos
# Los centros de siempre (24-10-2026): con ellos el primer tramo de cada río sigue dando lo mismo.
HISTORICOS = {"chira": (-4.8801, -81.0216), "huallaga": (-9.29601, -76.00207), "santa": (-8.80, -78.45)}
NUEVOS = {"mantaro": (-12.07, -75.21), "caplina": (-18.01, -70.25), "coata": (-15.50, -70.13), "lurin": (-12.27, -76.87),
          "canete": (-13.08, -76.39), "san_juan": (-13.41, -76.13), "pisco": (-13.71, -76.20), "huaura": (-11.11, -77.61),
          "chancay_huaral": (-11.495, -77.207)}
# Ríos sin estación de ANA trazados solo por su ciudad (bloque solo_trazo de cauces_alias.json): centrados en ella.
SOLO_TRAZO = {"moche": ((-8.11, -79.03), "Trujillo"), "reque": ((-6.77, -79.84), "Chiclayo"),
              "huatanay": ((-13.53, -71.97), "Cusco")}


def _caja(lon0, lat0, lon1, lat1):
    return shapely.MultiPolygon([shapely.box(lon0, lat0, lon1, lat1)])


def _parte(etiqueta, lon0, descartado=None, km=10.0):
    """Un tramo ya calculado (sin relieve): zona de 2 m y de 3 m como cajas junto a un río que corre por lat -12."""
    z2, z3 = _caja(lon0, -12.004, lon0 + 0.09, -11.996), _caja(lon0, -12.006, lon0 + 0.09, -11.994)
    linea = shapely.LineString([(lon0, -12.0), (lon0 + 0.09, -12.0)])
    p = zr.Resultado(rio_ana="x", centro=(-12.0, lon0 + 0.045), etiqueta=etiqueta, tramo_km=km, corredor_km2=50.0,
                     teselas=[f"T{lon0}"], segundos=1.0, descartado=descartado, tramo_wgs84=linea,
                     corredor_wgs84=linea.buffer(0.0225))
    p.zonas = [zr.ZonaCalculada("bajo_2m", 2, 2.0, round(zr.area_geodesica_km2(z2), 3), True, z2),
               zr.ZonaCalculada("bajo_3m", 3, 3.0, round(zr.area_geodesica_km2(z3), 3), True, z3)]
    return p


@unittest.skipUnless(FALTA is None, f"faltan librerías del relieve: {FALTA}")
class TestVariosTramos(unittest.TestCase):
    def test_tramos_de_y_entradas(self):
        for rio in zr.TRAMOS:
            tramos = zr.tramos_de(rio)
            self.assertTrue(tramos, rio)
            for (lat, lon), etiqueta in tramos:
                self.assertTrue(-18.5 <= lat <= 0.1 and -81.5 <= lon <= -68.5, rio)
                self.assertTrue(etiqueta.strip(), rio)
        # los ríos con dos tramos conservan primero el centro de siempre
        for rio, centro in HISTORICOS.items():
            tramos = zr.tramos_de(rio)
            self.assertEqual(len(tramos), 2, rio)
            self.assertEqual(tramos[0][0], centro)
        self.assertEqual([e for _, e in zr.tramos_de("chira")][1], "la ciudad de Sullana")
        self.assertIn("Huánuco", zr.tramos_de("huallaga")[1][1])
        self.assertIn("Huaraz", zr.tramos_de("santa")[1][1])
        self.assertEqual(zr.tramos_de("huallaga")[1][0], (-9.93, -76.24))
        self.assertEqual(zr.tramos_de("santa")[1][0], (-9.53, -77.53))
        self.assertEqual(zr.tramos_de("chira")[1][0], (-4.90, -80.69))
        for rio, centro in NUEVOS.items():
            self.assertEqual([c for c, _ in zr.tramos_de(rio)], [centro], rio)
        for rio, (centro, ciudad) in SOLO_TRAZO.items():
            self.assertEqual([c for c, _ in zr.tramos_de(rio)], [centro], rio)
            self.assertIn(ciudad, zr.tramos_de(rio)[0][1], rio)
        self.assertEqual(zr.tramos_de("mantaro")[0][1], "el valle del Mantaro en Huancayo")
        self.assertEqual(zr.tramos_de("nada"), [])
        self.assertTrue(set(zr.TRAMOS).isdisjoint(zr.DESCARTADOS))

    def test_el_indice_del_repo_sigue_a_tramos(self):
        # cada río de TRAMOS tiene su resultado en _indice.json, calculado con los mismos centros y en el mismo orden
        indice = json.loads((cz.DATOS / zr.INDICE).read_text(encoding="utf-8"))
        for rio in zr.TRAMOS:
            entrada = indice[rio]
            guardados = [(t["centro"]["lat"], t["centro"]["lon"]) for t in entrada.get("tramos") or [entrada]]
            self.assertEqual(guardados, [c for c, _ in zr.tramos_de(rio)], rio)
            self.assertEqual("tramos" in entrada, len(zr.tramos_de(rio)) > 1, rio)
        # San Juan: el trazo de ANA termina ~18 km aguas arriba de Chincha; queda fuera con su motivo
        self.assertEqual(indice["san_juan"]["estado"], "descartado")
        self.assertTrue(indice["san_juan"]["motivo"].startswith("el centro queda a 17.8 km del trazo de ANA"))
        # los tres ríos sin estación pasaron el control
        for rio in SOLO_TRAZO:
            self.assertEqual(indice[rio]["estado"], "hecho", rio)
            self.assertLess(indice[rio]["fraccion_2m"], zr.MAX_FRACCION_2M, rio)

    def _tramo(self, centro, lineas, largo_m=None):
        """(tramo, todo) de tramo_util en metros UTM, como los arma calcular()."""
        lat, lon = centro
        a_m = pyproj.Transformer.from_crs(4326, zr.epsg_utm(lon), always_xy=True)
        lm = [list(zip(*a_m.transform([p[0] for p in l], [p[1] for p in l]))) for l in lineas]
        return zr.tramo_util(lm, a_m.transform(lon, lat), largo_m or zr.TRAMO_KM * 1000)

    def test_los_tramos_del_indice_salen_del_trazo(self):
        # el tramo de cada centro 'hecho' en _indice.json mide lo mismo con el código de hoy y la copia del
        # trazo del repo: si un cambio en tramo_util o encadenar (o una copia nueva del trazo) mueve un tramo
        # ya calculado, se ve aquí y hay que recalcular esas zonas
        indice = json.loads((cz.DATOS / zr.INDICE).read_text(encoding="utf-8"))
        for rio in zr.TRAMOS:
            lineas = zr.lineas_del_cauce(zr.leer_cauce(rio))
            guardados = indice[rio].get("tramos") or [indice[rio]]
            for (centro, etiqueta), g in zip(zr.tramos_de(rio), guardados):
                if g["estado"] == "hecho":
                    tramo, _ = self._tramo(centro, lineas)
                    self.assertEqual(round(tramo.length / 1000, 1), g["tramo_km"], f"{rio}: {etiqueta}")

    def test_huatanay_de_la_carta_nacional(self):
        # el trazo IGN del Huatanay son 30 piezas con ocho islas: la cadena que sale del Cusco llega hasta el
        # Vilcanota (antes volvía por el otro brazo de una isla y se cortaba a los 11 km); el tramo centrado en
        # el Cusco, a 1,9 km de la punta de arriba, toma 31,9 km de los ~36,6 (la ventana de 60 km no se corre
        # en un río más corto que ella)
        centro = SOLO_TRAZO["huatanay"][0]
        lineas = zr.lineas_del_cauce(zr.leer_cauce("huatanay"))
        self.assertEqual(len(lineas), 30)
        tramo, todo = self._tramo(centro, lineas)
        entero, _ = self._tramo(centro, lineas, largo_m=1e6)      # ventana más larga que el río
        self.assertAlmostEqual(todo.length / 1000, 39.8, delta=0.1)
        self.assertTrue(36.0 < entero.length / 1000 < 37.5, entero.length)
        self.assertAlmostEqual(tramo.length / 1000, 31.9, delta=0.05)
        a_g = pyproj.Transformer.from_crs(zr.epsg_utm(centro[1]), 4326, always_xy=True)
        lons = sorted(a_g.transform(*entero.coords[i])[0] for i in (0, -1))
        self.assertLess(lons[0], -71.98)          # la punta de arriba, en el Cusco
        self.assertGreater(lons[1], -71.72)       # la junta con el Vilcanota

    def test_tramos_pedidos_en_la_linea_de_comandos(self):
        self.assertEqual(zr.tramos_pedidos("huallaga", [], []), zr.tramos_de("huallaga"))
        self.assertEqual(zr.tramos_pedidos("rimac", [], ["Lima"]), [((-12.02, -76.93), "Lima")])
        with self.assertRaises(ValueError):
            zr.tramos_pedidos("huallaga", [], ["Huánuco"])        # ¿cuál de los dos tramos?
        self.assertEqual(zr.tramos_pedidos("otro", ["-7.1,-78.5", "-6.8,-78.7"], ["X"]),
                         [((-7.1, -78.5), "X"), ((-6.8, -78.7), "la estación de ANA")])
        self.assertEqual(zr.tramos_pedidos("rimac", ["-12.0,-77.0"], []), [((-12.0, -77.0), "la ciudad de Lima (de Chosica al mar)")])
        for centros, etiquetas in ((["-7.1,-78.5"], ["X", "Y"]), (["-7.1"], []), (["a,b"], [])):
            with self.assertRaises(ValueError):
                zr.tramos_pedidos("otro", centros, etiquetas)
        with self.assertRaises(ValueError):
            zr.tramos_pedidos("otro", [], [])                       # no está en TRAMOS y no dio --centro

    def test_area_y_largo_sobre_el_elipsoide(self):
        g = shapely.Polygon([(-76.0, -12.0), (-75.99, -12.0), (-75.99, -11.99), (-76.0, -11.99)])
        geod = pyproj.Geod(ellps="WGS84")
        esperado = abs(geod.geometry_area_perimeter(g)[0]) / 1e6
        self.assertAlmostEqual(zr.area_geodesica_km2(g), esperado, places=6)
        self.assertAlmostEqual(esperado, 1.0880 * 1.1057, delta=0.01)          # ~1,09 km x 1,11 km a 12° S
        con_hueco = shapely.Polygon(g.exterior.coords, [[(-75.998, -11.998), (-75.992, -11.998), (-75.992, -11.992), (-75.998, -11.992)]])
        hueco = zr.area_geodesica_km2(shapely.box(-75.998, -11.998, -75.992, -11.992))
        self.assertAlmostEqual(zr.area_geodesica_km2(con_hueco), esperado - hueco, places=6)
        self.assertAlmostEqual(zr.area_geodesica_km2(shapely.MultiPolygon([g, shapely.box(-75.9, -12.0, -75.89, -11.99)])),
                               2 * esperado, delta=0.001)
        self.assertEqual(zr.area_geodesica_km2(shapely.MultiPolygon()), 0.0)
        # dos tramos que se pisan: la unión de las líneas cuenta el pedazo común una vez
        a = shapely.LineString([(-76.0, -12.0), (-75.9, -12.0)])
        b = shapely.LineString([(-75.95, -12.0), (-75.85, -12.0)])
        un = zr.longitud_geodesica_km(shapely.union_all([a, b], grid_size=1e-7))
        self.assertAlmostEqual(un, 1.5 * zr.longitud_geodesica_km(a), delta=0.01)

    def test_union_de_tramos_que_se_pisan(self):
        a, b = _parte("la ciudad A", -76.0), _parte("la ciudad B", -75.95)    # se pisan en 0,04 grados
        r = zr.unir("x", [a, b])
        self.assertTrue(r.ok)
        self.assertEqual([z.subtipo for z in r.zonas], ["bajo_2m", "bajo_3m"])
        union2 = shapely.union_all([a.zonas[0].geom_wgs84, b.zonas[0].geom_wgs84])
        self.assertAlmostEqual(r.area("bajo_2m"), zr.area_geodesica_km2(union2), delta=0.001)
        self.assertLess(r.area("bajo_2m"), a.area("bajo_2m") + b.area("bajo_2m"))
        self.assertGreater(r.area("bajo_2m"), max(a.area("bajo_2m"), b.area("bajo_2m")))
        self.assertTrue(r.zonas[0].geom_wgs84.is_valid and r.zonas[0].geom_wgs84.geom_type == "MultiPolygon")
        self.assertAlmostEqual(r.tramo_km, zr.longitud_geodesica_km(shapely.LineString([(-76.0, -12.0), (-75.86, -12.0)])), delta=0.15)
        corredores = shapely.union_all([a.corredor_wgs84, b.corredor_wgs84])
        self.assertAlmostEqual(r.corredor_km2, zr.area_geodesica_km2(corredores), delta=0.1)
        self.assertLess(r.corredor_km2, zr.area_geodesica_km2(a.corredor_wgs84) + zr.area_geodesica_km2(b.corredor_wgs84))
        self.assertEqual((r.centro, r.etiqueta), (a.centro, a.etiqueta))
        self.assertEqual(r.teselas, ["T-76.0", "T-75.95"])
        self.assertEqual(r.segundos, 2.0)
        self.assertIn("tramos de 10 km alrededor de la ciudad A y de 10 km alrededor de la ciudad B", zr.metodo(r))
        self.assertTrue(zr.metodo(r).startswith("HAND sobre Copernicus GLO-30, umbral ~2 m / ~3 m, tramos de"))
        # con tres tramos: "A, de B y de C"
        tres = zr.unir("x", [a, b, _parte("la ciudad C", -75.5)])
        self.assertIn("alrededor de la ciudad A, de 10 km alrededor de la ciudad B y de 10 km alrededor de la ciudad C", zr.metodo(tres))
        # el archivo sigue siendo una zona por umbral y el cargador lo acepta tal cual
        fc = zr.coleccion(r)
        self.assertEqual([f["properties"]["clave"] for f in fc["features"]], ["x:relieve:2", "x:relieve:3"])
        self.assertEqual([t["centro"]["etiqueta"] for t in fc["tramos"]], ["la ciudad A", "la ciudad B"])
        filas = cz.validar("x", json.loads(json.dumps(fc)))
        self.assertEqual([f["subtipo"] for f in filas], ["bajo_2m", "bajo_3m"])
        for x, y in json.loads(filas[0]["geom"])["coordinates"][0][0]:
            self.assertEqual((round(x, 5), round(y, 5)), (x, y))
        with tempfile.TemporaryDirectory() as d:
            zr.anotar_indice(Path(d), r)
            entrada = json.loads((Path(d) / zr.INDICE).read_text(encoding="utf-8"))["x"]
            self.assertEqual(entrada["estado"], "hecho")
            self.assertEqual([t["estado"] for t in entrada["tramos"]], ["hecho", "hecho"])
            self.assertEqual(entrada["tramos"][1]["km2"]["bajo_2m"], b.area("bajo_2m"))
        texto = zr.linea_resumen(r)
        self.assertTrue(texto.startswith("x: hecho; 2 tramos,"))
        self.assertIn("\n  - la ciudad B: hecho; tramo 10 km", texto)

    def test_tramo_descartado_queda_fuera_y_sin_ninguno_el_rio_tampoco(self):
        a = _parte("la ciudad A", -76.0)
        b = _parte("la ciudad B", -75.5, descartado="la zona de 2 m cubre el 30% del corredor")
        r = zr.unir("x", [a, b])
        self.assertTrue(r.ok)
        self.assertAlmostEqual(r.area("bajo_2m"), a.area("bajo_2m"), delta=0.002)
        self.assertNotIn("ciudad B", zr.metodo(r))
        self.assertIn("tramo de 10 km alrededor de la ciudad A.", zr.metodo(r))
        fc = zr.coleccion(r)
        self.assertEqual([(t["estado"], t["motivo"]) for t in fc["tramos"]],
                         [("hecho", None), ("descartado", "la zona de 2 m cubre el 30% del corredor")])
        self.assertIn("DESCARTADO (la zona de 2 m", zr.linea_resumen(r))
        # ninguno pasa: el río queda descartado con los motivos de cada tramo, sin zonas
        a.descartado = "alguna zona no toca el cauce"
        r = zr.unir("x", [a, b])
        self.assertFalse(r.ok)
        self.assertTrue(r.descartado.startswith("ningún tramo pasó el control (la ciudad A: alguna zona no toca el cauce; la ciudad B:"))
        self.assertEqual(r.zonas, [])
        with self.assertRaises(cz.DatosInvalidos):
            cz.validar("x", zr.coleccion(r))


# Valle sintético en grados: río por el meridiano -75,5 de lat -12,70 a -12,30 (sube 3 m por km hacia el
# norte) y laderas de 0,03 m/m (0,9 m por celda de 30 m). Tesela GeoTIFF de 3 arcosegundos (PixelIsPoint)
# con el nombre de la del GLO-30 que toca (S13_W076). Los centros de las pruebas quedan a más de 5 km de
# las puntas del trazo: cada tramo de 10 km es una ventana entera. La variante con costa pone el mar al
# sur de LAT_COSTA en 0 m exactos (como el GLO-30) y el valle sube desde 0 m en la boca.
LON_RIO, LAT_SUR, LAT_NORTE, LAT_COSTA = -75.5, -12.70, -12.30, -12.66


def _tesela_sintetica(carpeta: Path, costa: float | None = None) -> None:
    paso = 1 / 1200
    lon0, lat0, ny, nx = -75.65, -12.15, 840, 360
    lats = lat0 - np.arange(ny) * paso
    lons = lon0 + np.arange(nx) * paso
    LON, LAT = np.meshgrid(lons, lats)
    datos = ((2000.0 if costa is None else 0.0) + (LAT - (costa or LAT_SUR)) * 111_000 * 0.003
             + np.abs(LON - LON_RIO) * 111_000 * math.cos(math.radians(12.5)) * 0.03).astype(np.float32)
    if costa is not None:
        datos[LAT < costa] = 0.0
    claves = (1, 1, 0, 3, 1024, 0, 1, 2, 1025, 0, 1, 2, 2048, 0, 1, 4326)
    tifffile.imwrite(carpeta / f"{zr.nombre_tesela(-12.5, -75.5)}.tif", datos, extratags=[
        (33550, "d", 3, (paso, paso, 0.0), False),
        (33922, "d", 6, (0.0, 0.0, 0.0, lon0, lat0, 0.0), False),
        (34735, "H", len(claves), claves, False)])


def _cauce_sintetico(sur: float = LAT_SUR) -> dict:
    lats = np.round(np.arange(sur, LAT_NORTE + 1e-9, 0.01), 5)
    return {"type": "FeatureCollection", "features": [{"type": "Feature", "properties": {},
            "geometry": {"type": "LineString", "coordinates": [[LON_RIO, float(la)] for la in lats]}}]}


@unittest.skipUnless(FALTA is None and tifffile is not None, f"faltan librerías del relieve: {FALTA or 'tifffile'}")
class TestCalculoConTeselaSintetica(unittest.TestCase):
    """El método completo (calcular, calcular_rio, main) sobre un valle sintético, sin red."""

    @classmethod
    def setUpClass(cls):
        cls.dir = tempfile.TemporaryDirectory()
        cls.dem = Path(cls.dir.name) / "teselas"
        cls.dem.mkdir()
        _tesela_sintetica(cls.dem)
        cls.fc = _cauce_sintetico()
        cls.dem_costa = Path(cls.dir.name) / "teselas_costa"
        cls.dem_costa.mkdir()
        _tesela_sintetica(cls.dem_costa, costa=LAT_COSTA)
        cls.fc_costa = _cauce_sintetico(sur=LAT_COSTA - 0.005)   # como los trazos de ANA, sigue ~550 m mar adentro
        logging.disable(logging.CRITICAL)

    @classmethod
    def tearDownClass(cls):
        logging.disable(logging.NOTSET)
        cls.dir.cleanup()

    @staticmethod
    def _sin_red(url):
        raise AssertionError(f"no debe bajar nada: {url}")

    def _rio(self, *centros, km=10.0):
        tramos = [((lat, lon), f"la estación {i + 1}") for i, (lat, lon) in enumerate(centros)]
        return zr.calcular_rio("sintetico", self.fc, tramos, self.dem, km, descargar=self._sin_red)

    def test_un_tramo_es_calcular_tal_cual(self):
        r = self._rio((-12.5, LON_RIO))
        sola = zr.calcular("sintetico", self.fc, (-12.5, LON_RIO), "la estación 1", self.dem, 10.0, descargar=self._sin_red)
        self.assertTrue(r.ok, r.descartado)
        self.assertEqual(r.partes, [])
        self.assertEqual([z.area_km2 for z in r.zonas], [z.area_km2 for z in sola.zonas])
        self.assertTrue(r.zonas[0].geom_wgs84.equals(sola.zonas[0].geom_wgs84))
        self.assertAlmostEqual(r.tramo_km, 10.0, delta=0.1)
        # HAND <= 2 m con laderas de 0,9 m por celda: 2 celdas por lado (~150 m de ancho) a lo largo de ~15 km
        # (el tramo y el cauce que entra en las puntas redondeadas del corredor); HAND <= 3 m: 3 por lado
        self.assertTrue(0.12 < r.area("bajo_2m") / 15.0 < 0.18, r.area("bajo_2m"))
        self.assertTrue(0.18 < r.area("bajo_3m") / 15.0 < 0.24, r.area("bajo_3m"))
        self.assertTrue(all(z.toca_cauce for z in r.zonas))
        self.assertTrue(r.tramo_wgs84.geom_type == "LineString" and r.corredor_wgs84.geom_type == "Polygon")
        self.assertAlmostEqual(r.corredor_wgs84.centroid.x, LON_RIO, delta=0.001)

    def test_dos_tramos_separados_y_que_se_pisan(self):
        separados = self._rio((-12.62, LON_RIO), (-12.38, LON_RIO))
        self.assertTrue(separados.ok, separados.descartado)
        p1, p2 = separados.partes
        self.assertAlmostEqual(separados.area("bajo_2m"), p1.area("bajo_2m") + p2.area("bajo_2m"),
                               delta=0.01 * (p1.area("bajo_2m") + p2.area("bajo_2m")))
        self.assertAlmostEqual(separados.tramo_km, 20.0, delta=0.2)
        self.assertEqual(len(separados.zonas[0].geom_wgs84.geoms), 2)       # dos manchas, una por tramo
        pisan = self._rio((-12.52, LON_RIO), (-12.48, LON_RIO))
        q1, q2 = pisan.partes
        self.assertTrue(pisan.ok)
        self.assertLess(pisan.area("bajo_2m"), q1.area("bajo_2m") + q2.area("bajo_2m") - 0.2)
        self.assertGreater(pisan.area("bajo_2m"), max(q1.area("bajo_2m"), q2.area("bajo_2m")))
        self.assertAlmostEqual(pisan.tramo_km, 10.0 + 4.4, delta=0.3)                 # 0,04° de lat entre centros
        self.assertEqual(len(pisan.zonas[0].geom_wgs84.geoms), 1)
        self.assertIn("tramos de 10 km alrededor de la estación 1 y de 10 km alrededor de la estación 2", zr.metodo(pisan))

    def test_centro_lejos_del_trazo_no_se_calcula(self):
        lejos = zr.calcular("sintetico", self.fc, (-12.5, -75.2), "la ciudad X", Path(self.dir.name) / "vacia", 10.0,
                            descargar=self._sin_red)                               # ni siquiera busca la tesela
        self.assertFalse(lejos.ok)
        self.assertTrue(lejos.descartado.startswith("el centro queda a 32."), lejos.descartado)
        self.assertIn("no pasaría por la ciudad X", lejos.descartado)
        # en un río con dos tramos, el lejano queda fuera y el otro sigue
        r = self._rio((-12.5, LON_RIO), (-12.5, -75.2))
        self.assertTrue(r.ok)
        self.assertEqual([p.ok for p in r.partes], [True, False])
        self.assertAlmostEqual(r.area("bajo_2m"), zr.area_geodesica_km2(r.partes[0].zonas[0].geom_wgs84), delta=0.002)
        self.assertEqual(r.partes[1].teselas, [])

    def test_el_mar_no_es_zona(self):
        # el río llega al mar: el corredor entra 2,5 km y, sin quitarlo, el mar que drena a la punta del trazo
        # (0 m, a menos de 2 m del río) quedaba como zona, como pasaba en el Chira, el Rímac y el Tumbes
        def boca():
            return zr.calcular("costa", self.fc_costa, (-12.64, LON_RIO), "la boca", self.dem_costa, 10.0, descargar=self._sin_red)
        con = boca()
        with mock.patch.object(zr, "COTA_MAR_M", -math.inf):
            antes = boca()
        self.assertTrue(con.ok, con.descartado)
        mar = shapely.box(-75.6, -12.75, -75.4, LAT_COSTA - 0.002)        # a más de ~200 m de la costa
        tierra = shapely.box(-75.6, LAT_COSTA + 0.01, -75.4, -12.2)
        for z_con, z_antes in zip(con.zonas, antes.zonas):
            self.assertLess(zr.area_geodesica_km2(z_con.geom_wgs84.intersection(mar)), 0.001, z_con.subtipo)
            self.assertGreater(zr.area_geodesica_km2(z_antes.geom_wgs84.intersection(mar)), 0.5, z_antes.subtipo)
            # en tierra queda igual, salvo los vértices que elige la simplificación (el anillo es otro): < 0,002 km2
            a, b = z_con.geom_wgs84.intersection(tierra), z_antes.geom_wgs84.intersection(tierra)
            self.assertLess(zr.area_geodesica_km2(a.symmetric_difference(b)), 0.002, z_con.subtipo)
            self.assertGreater(zr.area_geodesica_km2(a), 1.0, z_con.subtipo)
        self.assertLess(con.area("bajo_2m"), antes.area("bajo_2m"))

    def test_main_con_dos_centros(self):
        salida, visores = Path(self.dir.name) / "salida", Path(self.dir.name) / "visores"
        cauces = Path(self.dir.name) / "cauces"
        cauces.mkdir(exist_ok=True)
        (cauces / "sintetico.geojson").write_text(json.dumps(self.fc), encoding="utf-8")
        with redirect_stdout(io.StringIO()) as texto:
            codigo = zr.main(["--rio", "sintetico", "--cauces", str(cauces), "--dem-dir", str(self.dem), "--salida", str(salida),
                              "--centro=-12.62,-75.5", "--etiqueta", "A", "--centro=-12.38,-75.5", "--etiqueta", "B",
                              "--tramo-km", "10", "--visor", "--visores", str(visores)])
        self.assertEqual(codigo, 0)
        self.assertIn("sintetico: hecho; 2 tramos,", texto.getvalue())
        fc = json.loads((salida / "sintetico.geojson").read_text(encoding="utf-8"))
        self.assertEqual([t["centro"]["etiqueta"] for t in fc["tramos"]], ["A", "B"])
        self.assertEqual(len(cz.validar("sintetico", fc)), 2)
        indice = json.loads((salida / zr.INDICE).read_text(encoding="utf-8"))
        self.assertEqual(len(indice["sintetico"]["tramos"]), 2)
        self.assertTrue((visores / "_visor_sintetico.html").is_file())
        self.assertFalse((salida / "_visor_sintetico.html").exists())
        # una sola --etiqueta para un río de TRAMOS con dos tramos no se adivina
        with mock.patch.dict(zr.TRAMOS, {"sintetico": [{"centro": (-12.62, -75.5), "etiqueta": "A"},
                                                       {"centro": (-12.38, -75.5), "etiqueta": "B"}]}):
            self.assertEqual(zr.main(["--rio", "sintetico", "--cauces", str(cauces), "--dem-dir", str(self.dem),
                                      "--salida", str(salida), "--etiqueta", "C"]), 1)


# =============================================================================== cargador (solo stdlib)
def _fc(rio="rimac", **cambios):
    anillo = [[-76.9, -12.0], [-76.89, -12.0], [-76.89, -11.99], [-76.9, -11.99], [-76.9, -12.0]]
    base = {"metodo": "HAND sobre Copernicus GLO-30, umbral ~2 m / ~3 m, tramo de 60 km alrededor de la ciudad de Lima",
            "fuente": "Estimación SIFEC", "licencia": "Aviso Copernicus", "atribucion": "Copernicus; ANA",
            "fecha_fuente": "2026-10-20", "nota": "Estimación, no es un mapa oficial."}
    feats = []
    for n, subtipo, area in ((2, "bajo_2m", 1.5), (3, "bajo_3m", 2.5)):
        feats.append({"type": "Feature",
                      "properties": {**base, "clave": f"{rio}:relieve:{n}", "rio_ana": rio, "subtipo": subtipo, "area_km2": area},
                      "geometry": {"type": "MultiPolygon", "coordinates": [[anillo]]}})
    fc = {"type": "FeatureCollection", "rio_ana": rio, "tramo_km": 60, "descartado": None, "features": feats}
    fc.update(cambios)
    return fc


class TestValidarCargador(unittest.TestCase):
    def test_archivo_bueno(self):
        filas = cz.validar("rimac", _fc())
        self.assertEqual(len(filas), 2)
        self.assertEqual(filas[0]["clave"], "rimac:relieve:2")
        self.assertEqual(json.loads(filas[0]["geom"])["type"], "MultiPolygon")
        self.assertEqual(cz.resumen("rimac", filas), "Río rimac: 2 zonas (bajo_2m 1.50 km2, bajo_3m 2.50 km2)")

    def test_poligono_suelto_se_envuelve(self):
        fc = _fc()
        fc["features"][0]["geometry"] = {"type": "Polygon", "coordinates": fc["features"][0]["geometry"]["coordinates"][0]}
        self.assertEqual(json.loads(cz.validar("rimac", fc)[0]["geom"])["type"], "MultiPolygon")

    def _rechaza(self, fc, texto, rio="rimac"):
        with self.assertRaises(cz.DatosInvalidos) as cm:
            cz.validar(rio, fc)
        self.assertIn(texto, str(cm.exception))

    def test_lo_que_rechaza(self):
        self._rechaza(_fc(), "no coincide", rio="chillon")
        self._rechaza(_fc(rio_ana="chillon"), "no coincide")
        self._rechaza(_fc(descartado="terreno muy plano"), "descartado")
        self._rechaza(_fc(features=[]), "sin zonas")
        self._rechaza(_fc(), "solo letras", rio="Rímac")
        fc = _fc()
        fc["features"][1]["properties"]["clave"] = "rimac:relieve:2"
        self._rechaza(fc, "repetida")
        fc = _fc()
        fc["features"][1]["properties"]["clave"] = "chillon:relieve:3"
        self._rechaza(fc, "debe ser 'rimac:relieve:<n>'")
        fc = _fc()
        fc["features"][1]["properties"]["subtipo"] = "bajo_1m"
        self._rechaza(fc, "subtipo")
        fc = _fc()
        fc["features"][1]["properties"]["subtipo"] = "bajo_2m"
        self._rechaza(fc, "repetido")
        fc = _fc()
        fc["features"][0]["properties"]["area_km2"] = 0
        self._rechaza(fc, "area_km2")
        fc = _fc()
        fc["features"][0]["properties"]["licencia"] = "  "
        self._rechaza(fc, "falta licencia")
        fc = _fc()
        fc["features"][0]["properties"]["fecha_fuente"] = "20/10/2026"
        self._rechaza(fc, "fecha_fuente")
        fc = _fc()
        fc["features"][0]["geometry"] = {"type": "LineString", "coordinates": [[-76.9, -12.0], [-76.8, -12.0]]}
        self._rechaza(fc, "Polygon o MultiPolygon")
        fc = _fc()
        fc["features"][0]["geometry"]["coordinates"][0][0][-1] = [-76.95, -12.0]   # anillo sin cerrar
        self._rechaza(fc, "anillo")
        fc = _fc()
        fc["features"][0]["geometry"]["coordinates"][0][0][1] = [-12.0, -76.89]    # lat/lon al revés: fuera del Perú
        self._rechaza(fc, "fuera del Perú")

    def test_leer_salta_los_archivos_auxiliares(self):
        with tempfile.TemporaryDirectory() as d:
            (Path(d) / "rimac.geojson").write_text(json.dumps(_fc()), encoding="utf-8")
            (Path(d) / "_indice.json").write_text("{}", encoding="utf-8")
            (Path(d) / "_visor_rimac.html").write_text("<html>", encoding="utf-8")
            self.assertEqual(list(cz.leer(Path(d))), ["rimac"])

    def test_los_archivos_del_repo(self):
        # lo que hay en backend/data/cauces_zonas pasa el cargador (una zona por umbral y por río, también
        # en los ríos de varios tramos) y coincide con lo 'hecho' en _indice.json
        archivos = cz.leer(cz.DATOS)
        indice = json.loads((cz.DATOS / "_indice.json").read_text(encoding="utf-8"))
        self.assertTrue(archivos)
        for rio_ana, fc in archivos.items():
            filas = cz.validar(rio_ana, fc)
            self.assertEqual(sorted(f["subtipo"] for f in filas), ["bajo_2m", "bajo_3m"], rio_ana)
        self.assertEqual({r for r, e in indice.items() if e["estado"] == "hecho"}, set(archivos))


class CursorFalso:
    def __init__(self, hay_tabla=True, con_trazo=("rimac", "chillon")):
        self.hay_tabla, self.con_trazo, self.sql, self.rowcount = hay_tabla, con_trazo, [], 0
        self._res = None

    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False

    def execute(self, sql, params=None):
        self.sql.append((sql.strip().split("\n")[0], params))
        if "to_regclass" in sql:
            self._res = [(self.hay_tabla,)]
        elif "from rio_cauce where" in sql:
            self._res = [(r,) for r in params[0] if r in self.con_trazo]
        elif sql.startswith("delete"):
            self.rowcount = 3
            self._res = []

    def executemany(self, sql, filas):
        self.sql.append(("executemany", len(filas)))

    def fetchone(self):
        return self._res[0]

    def fetchall(self):
        return self._res


class ConexionFalsa:
    def __init__(self, cursor):
        self._cur = cursor

    def cursor(self):
        return self._cur


class TestMain(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.ruta = Path(self.dir.name)
        (self.ruta / "rimac.geojson").write_text(json.dumps(_fc()), encoding="utf-8")
        (self.ruta / "chillon.geojson").write_text(json.dumps(_fc("chillon")), encoding="utf-8")
        logging.disable(logging.CRITICAL)

    def tearDown(self):
        logging.disable(logging.NOTSET)
        self.dir.cleanup()

    def _main(self, *args, cursor=None):
        salida = io.StringIO()
        with mock.patch.object(cz, "conectar") as con:
            if cursor is not None:
                con.return_value.__enter__.return_value = ConexionFalsa(cursor)
            else:
                con.side_effect = AssertionError("la prueba en seco no debe conectar")
            with redirect_stdout(salida):
                codigo = cz.main(["--datos", str(self.ruta), *args])
        return codigo, salida.getvalue()

    def test_prueba_en_seco_no_conecta(self):
        codigo, texto = self._main()
        self.assertEqual(codigo, 0)
        self.assertIn("Río rimac: 2 zonas", texto)
        self.assertIn("2 ríos válidos, 4 zonas, 0 archivos con errores", texto)

    def test_un_archivo_malo_frena_todo(self):
        (self.ruta / "piura.geojson").write_text(json.dumps(_fc("piura", descartado="muy plano")), encoding="utf-8")
        codigo, texto = self._main()
        self.assertEqual(codigo, 1)
        self.assertIn("1 archivos con errores", texto)
        codigo, _ = self._main("--rio", "rimac")
        self.assertEqual(codigo, 0)
        self.assertEqual(self._main("--rio", "nada")[0], 1)
        self.assertEqual(self._main("--podar", "--rio", "rimac")[0], 1)

    def test_aplicar_upsert_sin_borrar(self):
        cur = CursorFalso()
        codigo, _ = self._main("--aplicar", cursor=cur)
        self.assertEqual(codigo, 0)
        self.assertIn(("executemany", 4), cur.sql)
        self.assertFalse(any(s[0].startswith("delete") for s in cur.sql))
        cur = CursorFalso()
        codigo, _ = self._main("--aplicar", "--podar", cursor=cur)
        self.assertEqual(codigo, 0)
        borrado = [s for s in cur.sql if s[0].startswith("delete")]
        self.assertEqual(len(borrado), 1)
        self.assertEqual(sorted(borrado[0][1][0]), ["chillon:relieve:2", "chillon:relieve:3", "rimac:relieve:2", "rimac:relieve:3"])

    def test_sin_tabla_o_sin_trazo(self):
        self.assertEqual(self._main("--aplicar", cursor=CursorFalso(hay_tabla=False))[0], 2)
        cur = CursorFalso(con_trazo=("rimac",))
        self.assertEqual(self._main("--aplicar", cursor=cur)[0], 1)   # chillon sin fila en rio_cauce: nada se escribe
        self.assertFalse(any(s[0] == "executemany" for s in cur.sql))

    def test_sin_dsn(self):
        salida = io.StringIO()
        with mock.patch.object(cz, "conectar", side_effect=RuntimeError("Falta SUPABASE_DB_URL")):
            with redirect_stdout(salida):
                self.assertEqual(cz.main(["--datos", str(self.ruta), "--aplicar"]), 2)


if __name__ == "__main__":
    unittest.main()
