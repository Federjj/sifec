"""
Zonas que podrían inundarse junto a los ríos del país, estimadas con el relieve (HAND), como se hizo
a mano para el Mashcón (docs/README-tecnico.md 5.6.7 "Método"). Este módulo deja el cálculo
reproducible: lee el trazo de ANA (backend/data/cauces/<rio>.geojson, el mismo que rio_cauce.geom),
baja las teselas públicas del Copernicus DEM GLO-30 (AWS, sin autenticación) y escribe
backend/data/cauces_zonas/<rio>.geojson, que carga backend/mapas/cargar_cauces_zonas.py a la tabla
rio_cauce_zona.

Es una ESTIMACIÓN hecha con el relieve, no un mapa oficial de inundación: no considera muros, puentes,
defensas ribereñas ni drenajes, y el error vertical del modelo (2 a 3 m) es del orden de los umbrales.
Por eso las zonas se rotulan por lo que significan ("Zona que podría inundarse si el río se desborda",
"Zona que también podría inundarse"), nunca en metros hacia el usuario.

Método (por río):
  1. Tramo útil: el trazo de ANA se une (linemerge; las piezas que no se tocan se encadenan por extremos
     a menos de 200 m, por el brazo más largo y sin volver por el otro brazo de una isla ni por la otra
     orilla de un río de doble línea) y se recorta a TRAMO_KM (60 km) centrados en la estación de ANA o en
     la ciudad principal que cruza (TRAMOS; cerca de una punta la ventana se corre, y si la pieza es más
     corta que la ventana se toma entera); el corredor es una franja de CORREDOR_M (2,5 km) a cada lado.
     Así el cálculo cabe en memoria con celdas de 30 m. El centro debe quedar a menos de DIST_CENTRO_MAX_M
     (10 km) del trazo: si no, el tramo no pasaría por ese lugar y no se calcula. Un río puede tener varios
     tramos (varios centros: el Huallaga en Huánuco y en Tingo María): cada uno se calcula y se controla
     aparte, con su corredor y su malla, y las zonas del río son la unión de las de los tramos que pasan el
     control (siempre una zona bajo_2m y una bajo_3m por río, como espera cargar_cauces_zonas.py; el área
     de la unión se mide sobre el elipsoide).
  2. Relieve: teselas Copernicus GLO-30 (1 arcosegundo, EPSG:4326, PixelIsPoint) leídas con tifffile y
     georreferenciadas con ModelTiepoint/ModelPixelScale (sin GDAL ni rasterio); se remuestrean con
     interpolación bilineal a una malla UTM de CELDA_M (30 m). Con cada tesela se baja su máscara de agua
     (Water Body Mask, carpeta AUXFILES del mismo bucket, la misma malla), que se toma del píxel más cercano.
  3. Cauce grabado: las celdas que cruza el trazo toman la cota del río (mínimo 3x3, mediana móvil a
     lo largo del tramo y mínimo acumulado aguas abajo, para quitar puentes y árboles del modelo de
     superficie) menos QUEMA_M, para que el agua del modelo llegue al río.
  4. Relleno de depresiones por inundación con prioridad (Barnes 2014) con epsilon, sembrado en el
     cauce y en el borde del corredor; dirección de flujo D8 sobre el relleno; cada celda se sigue hasta
     el río (salto de punteros). HAND = cota original de la celda - cota del río donde drena.
  5. Zonas: HAND <= ~2 m (subtipo bajo_2m, la web la dibuja más marcada que bajo_3m) y HAND <= ~3 m
     (bajo_3m, más tenue), solo celdas que drenan al río, a menos de DIST_MAX_M (1,5 km) y conectadas en el mapa con
     el cauce; filtro de mayoría 3x3, sin manchas ni huecos menores de MIN_CELDAS; polígonos suavizados
     (cierre y apertura de SUAVIZAR_M) y simplificados a SIMPLIFICAR_M (8 m; la vista los deja a ~6 m), 5 decimales.
     El mar no es zona: el GLO-30 pone el mar (y los canales del estuario) en 0 m exactos (COTA_MAR_M) y,
     como el trazo de ANA suele seguir mar adentro, el mar que drenaba a su punta quedaba "a menos de 2 m
     del río". Se quita solo de la zona, no de la hidrología: en el recálculo del 19-12-2026 la zona de
     2 m bajó 5,9 km2 en el Chira, 2,2 en el Rímac y 4,5 en el Tumbes, y los otros 17 ríos quedaron idénticos.
     Tampoco son zona los lagos, embalses, lagunas y estanques: el GLO-30 los deja planos a la cota de su
     espejo y la máscara de agua los marca como lago (LAGO_WBM); se quitan igual que el mar (y la tierra
     que solo se une al cauce a través de ellos). Desde el 21-12-2026: el embalse Gallito Ciego era 13,6 de
     los 19,2 km2 de la zona de 2 m del Jequetepeque; en el delta del Tumbes salen las langostineras (la de
     2 m bajó 1,3 km2); el Titicaca no llegaba a la del Coata (su trazo de ANA acaba a ~0,7 km del lago),
     pero sí las lagunas junto al río en Juliaca. Los ríos (código 3 de la máscara) no se quitan.
  6. Control de calidad: área por umbral, que la zona toque el cauce y que la de 2 m no supere
     MAX_FRACCION_2M (25 %) del corredor (si pasa, el relieve no distingue nada: el río se marca con nota
     y no se carga). Los ríos de DESCARTADOS (selva baja muy plana, y dos donde el modelo deja fuera a los
     pueblos junto al río: el delta del San Juan y el Zarumilla) no se calculan. Con varios tramos el
     control va por tramo: el que no pasa queda fuera de la unión con su motivo en _indice.json, y el
     río queda descartado solo si no pasa ninguno.

Se corre con un entorno propio (backend/requirements-relieve.txt), fuera del contenedor:
    python -m backend.mapas.zonas_relieve --rio rimac --dem-dir /ruta/teselas          # un río
    python -m backend.mapas.zonas_relieve --todos --dem-dir /ruta/teselas              # los de TRAMOS
    python -m backend.mapas.zonas_relieve --rio otro --centro=-7.15,-78.5 --etiqueta "ciudad X"
    python -m backend.mapas.zonas_relieve --rio otro --centro=-7.1,-78.5 --etiqueta X --centro=-6.8,-78.7 --etiqueta Y
Opciones:
    --rio NOMBRE      rio_ana (archivo backend/data/cauces/<rio>.geojson); se puede repetir
    --todos           todos los ríos de TRAMOS en orden de prioridad
    --centro=LAT,LON  centro del tramo (si no, los de TRAMOS); se repite para calcular varios tramos. Con "=":
                      con espacio, el Python 3.11 del venv toma "-7.1,..." por otra opción y se detiene
    --etiqueta TEXTO  cómo se llama el centro en el método ("estación Chosica"); una por --centro, en orden
    --tramo-km KM     largo del tramo (60 por defecto)
    --dem-dir DIR     carpeta donde se guardan las teselas (~43 MB cada una) y sus máscaras de agua (~0,1 MB); fuera del repo
    --salida DIR      carpeta de salida (backend/data/cauces_zonas por defecto)
    --descartes DIR   dónde dejar el GeoJSON de los ríos que no pasan el control (para mirarlos)
    --visor           escribe además <salida>/_visor_<rio>.html con la zona y el cauce para revisarlos
    --visores DIR     con --visor, otra carpeta para esas páginas (para no dejarlas junto a los datos)
"""
from __future__ import annotations

import argparse
import heapq
import json
import logging
import math
import sys
import time
import urllib.request
from dataclasses import dataclass, field
from datetime import date, datetime, timezone
from pathlib import Path

import numpy as np

if __package__ in (None, ""):   # permite también: python backend/mapas/zonas_relieve.py
    sys.path.insert(0, __file__.rsplit("backend", 1)[0])

log = logging.getLogger("zonas_relieve")

RAIZ = Path(__file__).resolve().parents[1]
CAUCES = RAIZ / "data" / "cauces"
SALIDA = RAIZ / "data" / "cauces_zonas"
INDICE = "_indice.json"       # resumen por río (hecho o descartado, km, km2, segundos) en la carpeta de salida

CELDA_M = 30.0                # celda de la malla UTM (el GLO-30 tiene 1 arcosegundo, ~30 m)
TRAMO_KM = 60.0               # largo máximo del tramo que se calcula
CORREDOR_M = 2500.0           # a cada lado del cauce
DIST_MAX_M = 1500.0           # una zona nunca se aleja más que esto del cauce
DIST_CENTRO_MAX_M = 10_000.0  # un centro más lejos del trazo no es de ese río (el más lejano de TRAMOS, el de Chiclayo, queda a 8,7 km del Reque)
UMBRALES = (("bajo_2m", 2.0, 2), ("bajo_3m", 3.0, 3))   # (subtipo, metros sobre el cauce, n de la clave)
QUEMA_M = 20.0                # cuánto se hunde el cauce para que el flujo del modelo llegue a él
EPSILON_M = 0.001             # pendiente mínima del relleno (para que D8 no tenga planicies)
MEDIANA_CELDAS = 21           # ventana de la mediana a lo largo del cauce (~630 m)
MIN_CELDAS = 12               # manchas o huecos más chicos se quitan (~1 ha)
SUAVIZAR_M = 12.0             # radio del cierre y la apertura de los polígonos (< CELDA_M / 2: no borra franjas de una celda)
SIMPLIFICAR_M = 8.0           # con 6 m los 20 ríos pasaban de 3 MB; sobre celdas de 30 m no se nota (la vista simplifica a ~6 m)
DECIMALES = 5
MAX_FRACCION_2M = 0.25        # si la zona de 2 m cubre más que esto del corredor, el relieve no distingue nada
COTA_MAR_M = 0.0              # el GLO-30 pone el mar en 0 m exactos: una celda a esa cota o menos no es zona
LAGO_WBM = 2                  # código de lago en la máscara de agua del GLO-30 (0 tierra, 1 mar, 2 lago, 3 río): no es zona
MAX_DESCARGA = 80_000_000     # bytes por tesela (pesan ~43 MB)

URL_TESELA = "https://copernicus-dem-30m.s3.amazonaws.com/{n}/{n}.tif"
URL_AGUA = "https://copernicus-dem-30m.s3.amazonaws.com/{n}/AUXFILES/{m}.tif"   # máscara de agua (WBM) de la tesela n
FUENTE = ("Estimación SIFEC: altura sobre el cauce (HAND) con el modelo de elevación Copernicus DEM GLO-30 "
          "(https://registry.opendata.aws/copernicus-dem/) y el trazo del río de ANA - GeoSNIRH")
LICENCIA = "Aviso Copernicus (uso libre citando la atribución); trazo del río: información pública de la ANA"
ATRIBUCION = ("Elaborado con Copernicus WorldDEM-30 © DLR e.V. 2010-2014 y © Airbus Defence and Space GmbH "
              "2014-2018, provisto bajo COPERNICUS por la Unión Europea y la ESA; todos los derechos reservados. "
              "Trazo del río: Autoridad Nacional del Agua (ANA) - GeoSNIRH")
FECHA_FUENTE = "2026-10-20"   # cuándo se bajaron las teselas (el GLO-30 público es la edición 2021-2023)
NOTA_ESTIMACION = ("Estimación hecha con el relieve: no considera muros, puentes, defensas ni drenajes y no es un "
                   "mapa oficial. El error vertical del modelo (2 a 3 m) es del orden de los umbrales: se lee como "
                   "'bajo' y 'algo bajo' junto al río, no como metros exactos. En zonas con edificios o árboles se "
                   "queda corta (es un modelo de superficie).")

# Dónde se centra el tramo de cada río (lat, lon) y cómo se llama ese centro en el método. Un río con
# varios tramos lleva una lista, uno por centro: el primero es el que ya tenía, así su cálculo no
# cambia. Un río que no está aquí necesita --centro. El orden es el de prioridad de --todos.
TRAMOS: dict[str, dict | list[dict]] = {
    "rimac": {"centro": (-12.02, -76.93), "etiqueta": "la ciudad de Lima (de Chosica al mar)"},
    "chillon": {"centro": (-11.83, -77.02), "etiqueta": "Lima Norte (de Puente Magdalena al mar)"},
    "piura": {"centro": (-5.19, -80.63), "etiqueta": "la ciudad de Piura"},
    "chira": [{"centro": (-4.8801, -81.0216), "etiqueta": "la estación Pte. Simón Rodríguez (valle bajo)"},
              {"centro": (-4.90, -80.69), "etiqueta": "la ciudad de Sullana"}],
    "tumbes": {"centro": (-3.65, -80.45), "etiqueta": "la ciudad de Tumbes y la estación El Tigre"},
    "cajamarca": {"centro": (-7.2294, -78.4131), "etiqueta": "la estación Jesús Túnel (de Jesús a la junta con el Condebamba)"},
    "jequetepeque": {"centro": (-7.25592, -79.09909), "etiqueta": "la estación Yónan Gore"},
    "santa": [{"centro": (-8.80, -78.45), "etiqueta": "el valle bajo del Santa (de Condorcerro al mar)"},
              {"centro": (-9.53, -77.53), "etiqueta": "la ciudad de Huaraz (de Recuay hacia Carhuaz)"}],
    "ica": {"centro": (-14.00, -75.71), "etiqueta": "la ciudad de Ica y la estación Los Molinos"},
    "chili": {"centro": (-16.42679, -71.67503), "etiqueta": "la estación Puente del Diablo (Arequipa)"},
    "mayo": {"centro": (-6.04, -76.96), "etiqueta": "la ciudad de Moyobamba"},
    "utcubamba": [{"centro": (-5.7557, -78.4316), "etiqueta": "la estación Los Naranjos (Bagua Grande)"},
                  {"centro": (-6.2088, -77.9032), "etiqueta": "la ciudad de Chachapoyas (el valle del Utcubamba, 4,5 km al noroeste)"}],
    "huallaga": [{"centro": (-9.29601, -76.00207), "etiqueta": "la estación Tingo María"},
                 {"centro": (-9.93, -76.24), "etiqueta": "la ciudad de Huánuco"}],
    "cumbaza": {"centro": (-6.4667, -76.3833), "etiqueta": "la estación Cumbaza (Tarapoto)"},
    "chancay_lambayeque": {"centro": (-6.625398, -79.305331), "etiqueta": "la estación Racarumi"},
    "la_leche": {"centro": (-6.37353, -79.46673), "etiqueta": "la estación Puchaca"},
    "zana": {"centro": (-6.803592, -79.289322), "etiqueta": "la estación Batan"},
    "chicama": {"centro": (-7.66069, -78.96109), "etiqueta": "la estación Salinar"},
    "tambo": {"centro": (-16.990456, -71.63873), "etiqueta": "la estación La Pascana"},
    "vilcanota": {"centro": (-13.42264, -71.85388), "etiqueta": "la estación Pisac"},
    # 19-12-2026: ciudades que tenían el río trazado pero sin zona (o con la zona de otro tramo). El Mantaro suma el
    # 22-12-2026 un tramo en La Oroya, sobre el trazo a 0,9 km de su junta con el Yauli y a 0,8 km del punto de La
    # Oroya de la capa CCPP_2017 (ver el Yauli, abajo)
    "mantaro": [{"centro": (-12.07, -75.21), "etiqueta": "el valle del Mantaro en Huancayo"},
                {"centro": (-11.5217, -75.9009), "etiqueta": "la ciudad de La Oroya (el Mantaro en su junta con el Yauli)"}],
    "caplina": {"centro": (-18.01, -70.25), "etiqueta": "la ciudad de Tacna"},
    "coata": {"centro": (-15.50, -70.13), "etiqueta": "la ciudad de Juliaca"},
    "lurin": {"centro": (-12.27, -76.87), "etiqueta": "el valle bajo del Lurín (Cieneguilla, Pachacámac y Lurín)"},
    "canete": {"centro": (-13.08, -76.39), "etiqueta": "San Vicente de Cañete (de Zúñiga al mar)"},
    # 21-12-2026: el trazo llega al mar por el Chico y el Matagente (sigue_por de cauces_alias.json), que se abren
    # en Conta; antes acababa a 17,8 km de Chincha y no se calculaba. Un tramo por brazo, cada uno en el punto del
    # trazo más cercano a su pueblo: el Chico pasa a 5,2 km de la Plaza de Armas de Chincha Alta y el Matagente a
    # 2,1 km de El Carmen. Desde el 22-12-2026 está en DESCARTADOS (el delta): --todos no lo calcula
    "san_juan": [{"centro": (-13.4647, -76.131), "etiqueta": "la ciudad de Chincha (el río Chico, 5,2 km al sur, y el San Juan aguas arriba de Conta)"},
                 {"centro": (-13.4812, -76.0623), "etiqueta": "El Carmen (el río Matagente, de Conta al mar)"}],
    "pisco": {"centro": (-13.71, -76.20), "etiqueta": "la ciudad de Pisco y el valle bajo"},
    "huaura": {"centro": (-11.11, -77.61), "etiqueta": "Huacho y Huaura (de Sayán al mar)"},
    "chancay_huaral": {"centro": (-11.495, -77.207), "etiqueta": "la ciudad de Huaral y el valle bajo del Chancay"},
    # 19-12-2026: ríos sin estación de ANA, trazados solo por su ciudad (bloque solo_trazo de
    # backend/data/rios/cauces_alias.json) y centrados en ella. El Moche pasa a 3,5 km del punto de Trujillo
    # de frontend/src/data/cities.js, el Reque a 8,6 km del de Chiclayo y el Huatanay cruza el Cusco
    "moche": {"centro": (-8.11, -79.03), "etiqueta": "la ciudad de Trujillo y el valle bajo del Moche"},
    "reque": {"centro": (-6.77, -79.84), "etiqueta": "la parte baja del Reque, al sur de Chiclayo (hasta el mar)"},
    "huatanay": {"centro": (-13.53, -71.97), "etiqueta": "la ciudad del Cusco y el valle del Huatanay"},
    # 21-12-2026: ciudades del selector con un río trazado al lado y sin zona, centradas en el punto del
    # trazo más cercano a la ciudad (el Tumilaca pasa a 0,8 km del punto de Moquegua de cities.js, el
    # Utcubamba a 4,5 km del de Chachapoyas y el Pachachaca a 6,5 km del de Abancay)
    "tumilaca": {"centro": (-17.186, -70.9363), "etiqueta": "la ciudad de Moquegua y el valle del Tumilaca"},
    "pachachaca": {"centro": (-13.6723, -72.927), "etiqueta": "la ciudad de Abancay (el valle del Pachachaca, 6,5 km al suroeste)"},
    # 21-12-2026: ríos recién trazados que pasan por un pueblo (población 2017 de su centro poblado, capa CCPP_2017
    # del INEI). El Chonta es un río de solo_trazo (cauces_alias.json): se trazó para Baños del Inca (13 455, pegado a
    # Cajamarca) y Llacanora, que no tenían río, y su tramo va en el punto de su solo_trazo, a 0,6 km de Baños del
    # Inca. El Yauli, en su junta con el Mantaro, cruza La Oroya (11 805) y Santa Rosa de Sacco (9 038): unos 20 800
    # entre los dos. Los dos son más cortos que la ventana: cada tramo es una pieza entera. El trazo del Chonta se
    # corta en su junta con el Mashcón (excluir_cerca_de) y sigue 8,2 km por Llacanora (radio_m 3000): desde el
    # 22-12-2026 esa pieza es otro tramo (la zona de la de arriba acababa a 1,7 km de la plaza de Llacanora, a 0,2 km
    # del río). El tramo del Yauli lleva el nombre de Santa Rosa de Sacco: el punto de La Oroya de la capa CCPP_2017
    # queda a 0,06 km del Mantaro y a 0,13 km del Yauli, y la web toma el río más cercano (el Mantaro, con su tramo
    # en La Oroya)
    "chonta": [{"centro": (-7.1639, -78.4659), "etiqueta": "Baños del Inca (el valle del Chonta hasta su junta con el Mashcón)"},
               {"centro": (-7.1953, -78.4265), "etiqueta": "Llacanora (el Chonta aguas abajo de su junta con el Mashcón)"}],
    "yauli": {"centro": (-11.5214, -75.9088), "etiqueta": "Santa Rosa de Sacco y La Oroya del lado del Yauli (todo el Yauli, hasta su junta con el Mantaro)"},
    # 22-12-2026: ríos trazados que pasan por una ciudad de 20 000 habitantes o más (población 2017 de su centro
    # poblado, capa CCPP_2017 del INEI), centrados en el punto del trazo más cercano a la ciudad. El Ichu
    # (solo_trazo de cauces_alias.json) cruza Huancavelica (35 323) y la separa de Ascensión (15 376); su ventana acaba
    # 3,6 km río arriba de Acoria (1351, a 76 m del río), que con un solo tramo veía la zona a 0,6 km y la web le decía
    # "Fuera de la zona": un segundo tramo, centrado en Acoria, baja hasta el Mantaro. El Zarumilla pasa a 3,7 km de
    # la Plaza de Armas de Zarumilla (22 963), junto a La Curva (14 391) y Aguas Verdes, y es la frontera con Ecuador
    # en su parte baja; es más corto que la ventana y se toma entero (desde el 22-12-2026 está en DESCARTADOS: los
    # techos del modelo de superficie dejaban fuera a sus pueblos). El Cunas no entra: pasa a 0,2 km de Chupaca
    # (14 450), pero no llega a 20 000 ni es un río de solo_trazo, como el Chonta, ni junta dos pueblos, como el Yauli
    "ichu": [{"centro": (-12.7851, -74.9737), "etiqueta": "la ciudad de Huancavelica, Ascensión y Yauli"},
             {"centro": (-12.6419, -74.8616), "etiqueta": "Acoria (el Ichu hasta su junta con el Mantaro)"}],
    "zarumilla": {"centro": (-3.4872, -80.2446), "etiqueta": "Zarumilla y Aguas Verdes (todo el Zarumilla, de Matapalo al mar)"},
}
# Ríos de selva baja muy plana: la altura sobre el drenaje no distingue nada (la llanura entera queda a
# menos de 3 m del río en el modelo) y la orilla cambia cada año. No se calculan y quedan con nota. Desde el
# 22-12-2026 también dos de TRAMOS (sus centros quedan ahí para cuando haya cómo calcularlos) donde la zona
# dejaba fuera a los pueblos que están al nivel del río y la web les decía "Fuera de la zona ..., a X m": eso
# es peor que no tener zona. Volver a calcularlos con --centro.
DESCARTADOS: dict[str, str] = {
    "amazonas": "selva baja muy plana: el HAND no distingue la llanura de inundación del resto",
    "ucayali": "selva baja muy plana: el HAND no distingue la llanura de inundación del resto",
    "napo": "selva baja muy plana: el HAND no distingue la llanura de inundación del resto",
    "nanay": "selva baja muy plana: el HAND no distingue la llanura de inundación del resto",
    "itaya": "selva baja muy plana: el HAND no distingue la llanura de inundación del resto",
    "maranon": "la fila es un solo río de 1723 km y sus estaciones de Loreto (Nauta, San Regis, Borja) están en selva baja "
               "muy plana; el tramo alto (Balsas, Corral Quemado) queda pendiente como río aparte",
    # 21-12-2026: pasa el control del 25 % (12 %), pero la zona es el propio río: el GLO-30 deja plana su lámina
    # y, como es un modelo de superficie, la copa del bosque tapa la llanura
    "madre_de_dios": "selva baja: el HAND no distingue la llanura de inundación (el modelo de superficie toma la copa del "
                     "bosque); en Puerto Maldonado la zona de 2 m sería casi solo la lámina del río (35,7 de 36,1 km2)",
    # 22-12-2026: el Chico y el Matagente corren elevados sobre su delta (en el modelo, la llanura de al lado queda
    # a la cota del cauce o más abajo y drena al mar, no al río): Puquio Santo Alto, 0,3 m sobre el cauce, tenía
    # HAND 23 m; Punta La Isla, 0,9 m bajo el cauce, no drenaba al río, y a Tambo de Mora (5656 hab.), a 240 m del
    # río, la web le decía "Fuera de la zona que podría inundarse, a 160 m"
    "san_juan": "delta: el Chico y el Matagente corren elevados sobre la llanura y el HAND no la ve; dejaba fuera a "
                "pueblos al nivel del río (Tambo de Mora, Puquio Santo Alto, Punta La Isla) y la web les decía "
                "\"Fuera de la zona\"",
    # 22-12-2026: el GLO-30 es un modelo de superficie: los techos y los árboles suben los pueblos 4 a 5 m sobre el
    # río, aunque el suelo esté a menos de 1 m; ninguno de los 21 centros poblados quedaba dentro
    "zarumilla": "modelo de superficie: los techos y los árboles dejan fuera a los pueblos junto al cauce (Aguas "
                 "Verdes, HAND 4,2 m con el suelo a 0-0,9 m sobre el río; ninguno de sus 21 centros poblados "
                 "quedaba dentro) y la web les decía \"Fuera de la zona\"",
}


# ----------------------------------------------------------------------------- teselas Copernicus
def nombre_tesela(lat: float, lon: float) -> str:
    """Nombre de la tesela GLO-30 que contiene el punto: la esquina es floor(lat), floor(lon) ('S07_00_W079_00')."""
    la, lo = math.floor(lat), math.floor(lon)
    ns = f"{'N' if la >= 0 else 'S'}{abs(la):02d}_00"
    ew = f"{'E' if lo >= 0 else 'W'}{abs(lo):03d}_00"
    return f"Copernicus_DSM_COG_10_{ns}_{ew}_DEM"


def teselas_para(lat_min: float, lat_max: float, lon_min: float, lon_max: float) -> list[str]:
    nombres = []
    for la in range(math.floor(lat_min), math.floor(lat_max) + 1):
        for lo in range(math.floor(lon_min), math.floor(lon_max) + 1):
            nombres.append(nombre_tesela(la + 0.5, lo + 0.5))
    return nombres


def nombre_agua(nombre: str) -> str:
    """Nombre de la máscara de agua (Water Body Mask) de la tesela: '..._W070_00_DEM' -> '..._W070_00_WBM'."""
    return nombre.removesuffix("_DEM") + "_WBM"


def url_agua(nombre: str) -> str:
    return URL_AGUA.format(n=nombre, m=nombre_agua(nombre))


def descargar_tesela(nombre: str, carpeta: Path, descargar=None, url: str | None = None) -> Path:
    """Baja la tesela (o el archivo nombre.tif de url) a carpeta si no está (archivo parcial: se escribe con .parte y se renombra al final)."""
    carpeta.mkdir(parents=True, exist_ok=True)
    ruta = carpeta / f"{nombre}.tif"
    if ruta.is_file() and ruta.stat().st_size > 0:
        return ruta
    url = url or URL_TESELA.format(n=nombre)
    log.info("Bajando %s", url)
    if descargar is None:
        with urllib.request.urlopen(url, timeout=120) as resp:
            datos = resp.read(MAX_DESCARGA + 1)
    else:
        datos = descargar(url)
    if len(datos) > MAX_DESCARGA:
        raise ValueError(f"La tesela {nombre} pesa más de {MAX_DESCARGA} bytes")
    parcial = ruta.with_suffix(".parte")
    parcial.write_bytes(datos)
    parcial.replace(ruta)
    return ruta


def descargar_agua(nombre: str, carpeta: Path, descargar=None) -> Path:
    """La máscara de agua de la tesela nombre (0,1 a 0,3 MB; la misma malla que la tesela), junto a ella en carpeta."""
    return descargar_tesela(nombre_agua(nombre), carpeta, descargar, url_agua(nombre))


@dataclass
class Tesela:
    """Una tesela ya leída: cotas (filas de norte a sur) y el centro del píxel (0, 0) en grados."""
    datos: np.ndarray
    lon0: float          # longitud del centro del primer píxel
    lat0: float          # latitud del centro del primer píxel (la más alta)
    paso: float          # grados por píxel (igual en lat y lon)

    @property
    def filas(self) -> int:
        return self.datos.shape[0]

    @property
    def columnas(self) -> int:
        return self.datos.shape[1]


def leer_tesela(ruta: Path, tipo=np.float32) -> Tesela:
    """
    GeoTIFF con tifffile: la georreferencia sale de ModelTiepoint, ModelPixelScale y GTRasterType (punto o
    área). Las cotas van en float32; la máscara de agua, con tipo=np.uint8 (sus códigos, sin pasar a float).
    """
    import tifffile

    with tifffile.TiffFile(ruta) as tif:
        pagina = tif.pages[0]
        etiquetas = pagina.tags
        datos = pagina.asarray().astype(tipo, copy=False)
        tie = etiquetas["ModelTiepointTag"].value
        escala = etiquetas["ModelPixelScaleTag"].value
        claves = etiquetas["GeoKeyDirectoryTag"].value if "GeoKeyDirectoryTag" in etiquetas else ()
    return tesela_desde_etiquetas(datos, tie, escala, claves)


def tesela_desde_etiquetas(datos: np.ndarray, tie, escala, claves=()) -> Tesela:
    """Arma la Tesela con las etiquetas GeoTIFF (separado de la lectura para poder probarlo sin archivos)."""
    i, j, _, x, y, _ = tie[:6]
    paso_x, paso_y = float(escala[0]), float(escala[1])
    if abs(paso_x - paso_y) > 1e-9:
        raise ValueError("La tesela no tiene píxeles cuadrados")
    tipo_pixel = _geokey(claves, 1025) or 1      # 1 = PixelIsArea, 2 = PixelIsPoint
    lon0 = float(x) - float(i) * paso_x
    lat0 = float(y) + float(j) * paso_y
    if tipo_pixel == 1:                           # el tiepoint es la esquina: el centro está medio píxel adentro
        lon0 += paso_x / 2
        lat0 -= paso_y / 2
    crs = _geokey(claves, 2048)
    if crs not in (None, 4326):
        raise ValueError(f"La tesela no está en EPSG:4326 (GeographicTypeGeoKey {crs})")
    return Tesela(datos=datos, lon0=lon0, lat0=lat0, paso=paso_x)


def _geokey(claves, clave: int):
    """Valor corto de una GeoKey del GeoKeyDirectoryTag (solo las que caben en el propio directorio)."""
    if not claves or len(claves) < 4:
        return None
    n = claves[3]
    for k in range(n):
        id_, lugar, cuenta, valor = claves[4 + 4 * k: 8 + 4 * k]
        if id_ == clave and lugar == 0 and cuenta == 1:
            return valor
    return None


def muestrear(teselas: list[Tesela], lats: np.ndarray, lons: np.ndarray, orden: int = 1) -> np.ndarray:
    """
    Valor en cada (lat, lon) dentro de la tesela que lo contiene; NaN fuera de todas. Cotas (orden=1):
    interpolación bilineal; códigos de una máscara (orden=0): el del píxel más cercano.
    """
    from scipy.ndimage import map_coordinates

    salida = np.full(lats.shape, np.nan, dtype=np.float32)
    pendiente = np.ones(lats.shape, dtype=bool)
    for t in teselas:
        filas = (t.lat0 - lats) / t.paso
        cols = (lons - t.lon0) / t.paso
        dentro = pendiente & (filas >= -0.5) & (filas <= t.filas - 0.5) & (cols >= -0.5) & (cols <= t.columnas - 0.5)
        if not dentro.any():
            continue
        valores = map_coordinates(t.datos, [filas[dentro], cols[dentro]], order=orden, mode="nearest")
        salida[dentro] = valores
        pendiente &= ~dentro
    return salida


# ----------------------------------------------------------------------------- malla UTM
def epsg_utm(lon: float) -> int:
    """Zona UTM sur para el Perú (17S, 18S o 19S): 32717, 32718, 32719."""
    return 32700 + int(math.floor((lon + 180) / 6) + 1)


@dataclass
class Malla:
    """Malla regular en metros (UTM): esquina superior izquierda (x0, y1), nx columnas, ny filas."""
    epsg: int
    x0: float
    y1: float
    nx: int
    ny: int
    celda: float = CELDA_M

    def centros(self) -> tuple[np.ndarray, np.ndarray]:
        xs = self.x0 + (np.arange(self.nx) + 0.5) * self.celda
        ys = self.y1 - (np.arange(self.ny) + 0.5) * self.celda
        return np.meshgrid(xs, ys)

    def fila_col(self, x: np.ndarray, y: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
        return np.floor((self.y1 - y) / self.celda).astype(int), np.floor((x - self.x0) / self.celda).astype(int)

    def caja(self, fila: int, col: int):
        import shapely
        x = self.x0 + col * self.celda
        y = self.y1 - (fila + 1) * self.celda
        return shapely.box(x, y, x + self.celda, y + self.celda)


def malla_para(limites: tuple[float, float, float, float], epsg: int, celda: float = CELDA_M, margen_m: float = 300.0) -> Malla:
    xmin, ymin, xmax, ymax = limites
    x0 = math.floor((xmin - margen_m) / celda) * celda
    y1 = math.ceil((ymax + margen_m) / celda) * celda
    nx = int(math.ceil((xmax + margen_m - x0) / celda))
    ny = int(math.ceil((y1 - (ymin - margen_m)) / celda))
    return Malla(epsg=epsg, x0=x0, y1=y1, nx=nx, ny=ny, celda=celda)


# ----------------------------------------------------------------------------- cauce
def leer_cauce(rio_ana: str, carpeta: Path = CAUCES) -> dict:
    ruta = carpeta / f"{rio_ana}.geojson"
    if not ruta.is_file():
        raise FileNotFoundError(f"No hay copia del trazo en {ruta} (backend/mapas/cargar_cauces.py la guarda)")
    return json.loads(ruta.read_text(encoding="utf-8"))


def lineas_del_cauce(fc: dict) -> list[list[list[float]]]:
    """Todas las líneas [lon, lat] del FeatureCollection (MultiLineString o LineString)."""
    lineas = []
    for f in fc.get("features", []):
        g = f.get("geometry") or {}
        if g.get("type") == "MultiLineString":
            lineas.extend(g["coordinates"])
        elif g.get("type") == "LineString":
            lineas.append(g["coordinates"])
    return [l for l in lineas if len(l) >= 2]


def tramo_util(lineas_m, centro_m: tuple[float, float], largo_m: float):
    """
    (tramo, todo): el tramo del río de largo_m centrado en el punto del cauce más cercano a centro_m y la
    unión de todas las líneas. Se unen los tramos de ANA (linemerge) y se toma la pieza más cercana al
    centro; si la pieza es más corta que largo_m, el tramo es toda la pieza, y si el centro queda a menos
    de largo_m / 2 de una punta, la ventana se corre para no acortarse.
    """
    import shapely
    from shapely.ops import linemerge, substring

    todo = shapely.MultiLineString(lineas_m)
    unido = linemerge(todo)
    piezas = list(unido.geoms) if unido.geom_type == "MultiLineString" else [unido]
    p = shapely.Point(centro_m)
    pieza = encadenar(piezas, min(piezas, key=lambda g: g.distance(p)))
    d, largo = pieza.project(p), pieza.length
    # Sin comparar fin - ini con largo_m: (d + 30 km) - (d - 30 km) puede dar 59 999,99999 y hasta el
    # 21-12-2026 eso corría el inicio de una ventana entera (el Chicama quedaba con 36,3 km de 60); y una
    # pieza más corta que la ventana se recortaba a [d - 30, d + 30] (Cajamarca, Coata, Huatanay)
    if largo <= largo_m:                    # río más corto que el tramo: la pieza entera
        ini, fin = 0.0, largo
    elif d <= largo_m / 2:                  # centro cerca del comienzo: la ventana se corre hacia adelante
        ini, fin = 0.0, largo_m
    elif d >= largo - largo_m / 2:          # cerca del final: hacia atrás
        ini, fin = largo - largo_m, largo
    else:
        ini, fin = d - largo_m / 2, d + largo_m / 2
    return substring(pieza, ini, fin), todo


TOL_UNION_M = 200.0   # dos piezas del trazo se encadenan si sus extremos quedan a menos de esto (como cargar_cauces)


def encadenar(piezas: list, inicial, tol_m: float = TOL_UNION_M):
    """
    Une a la pieza inicial, por sus dos extremos y de a una, las piezas cuyo extremo queda a menos de
    tol_m (los tramos de ANA, sobre todo los de la Carta Nacional IGN, no siempre se tocan). Si de un
    extremo salen varias (un afluente), se sigue por la más larga. Una pieza cuyo otro extremo cae a menos
    de tol_m de un nudo que ya está en la cadena (fuera de la punta de la que sale) es el otro brazo de una
    isla: no lleva a ningún lugar nuevo y se deja de lado. La Carta Nacional dibuja así el Huatanay en el
    Cusco, con ocho islas; antes se seguía el brazo más largo, la cadena volvía por él y se cortaba a los
    11 km de 37. Lo mismo con una pieza que corre junto a la cadena y vuelve a ella, aunque no a un nudo
    (_vuelve): la otra orilla de un río de doble línea o el otro brazo de una isla angosta. Así dibuja la
    Carta Nacional el Chico y el Matagente en Chincha; hasta el 21-12-2026 la cadena del San Juan bajaba al
    mar por una orilla del Chico y volvía por la otra (36,4 km de cadena en unos 20 km de río). Devuelve
    una LineString.
    """
    import shapely

    coords = list(inicial.coords)
    nudos = [coords[0], coords[-1]]          # extremos de las piezas ya encadenadas
    sueltas = [g for g in piezas if g is not inicial]
    cambio = True
    while cambio and sueltas:
        cambio = False
        for extremo in (0, -1):
            punta = shapely.Point(coords[extremo])
            visitados = [shapely.Point(n) for n in nudos if n != coords[extremo]]
            cadena = shapely.LineString(coords)
            candidatas = []
            for g in list(sueltas):
                c = list(g.coords)
                d0, d1 = punta.distance(shapely.Point(c[0])), punta.distance(shapely.Point(c[-1]))
                if min(d0, d1) > tol_m:
                    continue
                c = c if d0 <= d1 else c[::-1]
                fin = shapely.Point(c[-1])
                if any(fin.distance(n) <= tol_m for n in visitados) or _vuelve(cadena, extremo, c, tol_m):
                    sueltas.remove(g)        # el otro brazo de una isla (o la otra orilla): vuelve a la cadena
                    cambio = True
                    continue
                candidatas.append((g.length, g, c))
            if not candidatas:
                continue
            _, g, c = max(candidatas, key=lambda t: t[0])
            sueltas.remove(g)
            coords = coords + c if extremo == -1 else c[::-1] + coords
            nudos.append(c[-1])
            cambio = True
    return shapely.LineString(coords)


def _vuelve(cadena, extremo: int, c: list, tol_m: float) -> bool:
    """
    Si la pieza c, que sale de la punta 'extremo' (0 o -1) de la cadena, vuelve a ella por su lado: su otro
    extremo queda a más de 2 tol_m de la punta (la pieza va a alguna parte) y a menos de tol_m de la cadena,
    en un punto a más de 2 tol_m de la punta medido a lo largo de ella, y la pieza entera corre a menos de
    2 tol_m de la cadena (en el San Juan, a 221 m como mucho; un meandro que vuelve cerca del río se aleja
    más). Una pieza corta junto a la punta no cuenta: es el empalme de siempre.
    """
    import shapely

    fin = shapely.Point(c[-1])
    punta = 0.0 if extremo == 0 else cadena.length
    if fin.distance(cadena.interpolate(punta)) <= 2 * tol_m or fin.distance(cadena) > tol_m:
        return False
    if abs(cadena.project(fin) - punta) <= 2 * tol_m:
        return False
    pieza = shapely.LineString(c)
    muestras = shapely.line_interpolate_point(pieza, np.linspace(0.0, pieza.length, int(pieza.length // tol_m) + 2))
    return bool(shapely.distance(muestras, cadena).max() <= 2 * tol_m)


def rasterizar_lineas(geom, malla: Malla, paso_m: float | None = None) -> tuple[np.ndarray, list[tuple[int, int]]]:
    """
    Celdas que cruza la geometría (líneas densificadas a paso_m) y el orden en que las cruza (para la
    mediana a lo largo del cauce). Las diagonales D8 bastan para la conectividad del cauce.
    """
    import shapely

    paso = paso_m or malla.celda / 2
    denso = shapely.segmentize(geom, paso)
    partes = list(denso.geoms) if hasattr(denso, "geoms") else [denso]
    mascara = np.zeros((malla.ny, malla.nx), dtype=bool)
    orden: list[tuple[int, int]] = []
    vistos = set()
    for parte in partes:
        xy = np.asarray(parte.coords)
        filas, cols = malla.fila_col(xy[:, 0], xy[:, 1])
        for f, c in zip(filas.tolist(), cols.tolist()):
            if 0 <= f < malla.ny and 0 <= c < malla.nx:
                mascara[f, c] = True
                if (f, c) not in vistos:
                    vistos.add((f, c))
                    orden.append((f, c))
    return mascara, orden


def cota_del_rio(dem: np.ndarray, rio: np.ndarray, orden: list[tuple[int, int]]) -> np.ndarray:
    """
    Cota del agua en las celdas del cauce: mínimo 3x3 (toma la lámina, no la orilla) y, a lo largo del
    tramo principal, mediana móvil y mínimo acumulado aguas abajo (el sentido es el de la cota: de más
    alto a más bajo). Quita puentes, árboles y edificios que el modelo de superficie pone sobre el río.
    """
    from scipy.ndimage import median_filter, minimum_filter

    minimo = minimum_filter(np.nan_to_num(dem, nan=np.inf), size=3, mode="nearest")
    cota = np.where(rio, minimo, np.nan).astype(np.float64)
    if len(orden) >= 3:
        f = np.array([o[0] for o in orden])
        c = np.array([o[1] for o in orden])
        v = cota[f, c]
        ok = np.isfinite(v)
        if ok.sum() >= 3:
            if (~ok).any():                      # celdas sin cota: se interpolan entre las vecinas con cota
                v = v.copy()
                v[~ok] = np.interp(np.flatnonzero(~ok), np.flatnonzero(ok), v[ok])
            ventana = min(MEDIANA_CELDAS, (len(v) // 2) * 2 - 1)
            if ventana >= 3:
                v = median_filter(v, size=ventana, mode="nearest")   # (signal.medfilt rellena con ceros los extremos)
            if v[0] < v[-1]:                     # el orden del trazo iba aguas arriba: se da vuelta
                v = np.minimum.accumulate(v[::-1])[::-1]
            else:
                v = np.minimum.accumulate(v)
            cota[f, c] = v
    return cota


# ----------------------------------------------------------------------------- hidrología de la malla
def rellenar(dem_quemado: np.ndarray, semillas: np.ndarray, valido: np.ndarray, eps: float = EPSILON_M) -> np.ndarray:
    """
    Relleno de depresiones por inundación con prioridad (Barnes, Lehman y Mulla 2014) con epsilon: desde las
    semillas (cauce y borde del corredor) se visita siempre la celda más baja pendiente y cada vecina
    toma max(su cota, cota de quien la alcanza + eps). Fuera de 'valido' no se entra. Devuelve inf donde
    no se llegó.
    """
    ny, nx = dem_quemado.shape
    plano = np.pad(dem_quemado.astype(np.float64), 1, constant_values=np.inf).ravel().tolist()
    cerrado = bytearray(np.pad(~valido, 1, constant_values=True).ravel().tobytes())
    relleno = plano[:]                       # las celdas no visitadas se sobreescriben al visitarlas
    ancho = nx + 2
    vecinos = (-ancho - 1, -ancho, -ancho + 1, -1, 1, ancho - 1, ancho, ancho + 1)
    cola: list[tuple[float, int]] = []
    sem = np.pad(semillas & valido, 1, constant_values=False).ravel()
    for i in np.flatnonzero(sem).tolist():
        cerrado[i] = 1
        heapq.heappush(cola, (plano[i], i))
    while cola:
        z, i = heapq.heappop(cola)
        for d in vecinos:
            j = i + d
            if cerrado[j]:
                continue
            cerrado[j] = 1
            zj = plano[j]
            if zj < z + eps:
                zj = z + eps
            relleno[j] = zj
            heapq.heappush(cola, (zj, j))
    salida = np.asarray(relleno, dtype=np.float64).reshape(ny + 2, nx + 2)[1:-1, 1:-1]
    salida[~valido] = np.inf
    return salida


_D8 = ((-1, -1), (-1, 0), (-1, 1), (0, -1), (0, 1), (1, -1), (1, 0), (1, 1))


def direccion_d8(relleno: np.ndarray, celda: float = CELDA_M) -> np.ndarray:
    """
    Índice plano de la celda a la que baja cada celda (la de mayor pendiente entre las 8 vecinas), o -1
    si ninguna vecina es más baja (semillas y salidas del corredor).
    """
    ny, nx = relleno.shape
    z = np.pad(relleno, 1, constant_values=np.inf)
    mejor = np.zeros((ny, nx), dtype=np.float64)
    destino = np.full((ny, nx), -1, dtype=np.int64)
    base = np.arange(ny * nx, dtype=np.int64).reshape(ny, nx)
    for df, dc in _D8:
        vecino = z[1 + df: 1 + df + ny, 1 + dc: 1 + dc + nx]
        dist = celda * (math.sqrt(2) if df and dc else 1.0)
        with np.errstate(invalid="ignore"):
            pendiente = (relleno - vecino) / dist
        gana = np.isfinite(pendiente) & (pendiente > mejor)
        mejor = np.where(gana, pendiente, mejor)
        destino = np.where(gana, base + df * nx + dc, destino)
    destino[~np.isfinite(relleno)] = -1
    return destino


def drenaje(destino: np.ndarray, rio: np.ndarray) -> np.ndarray:
    """
    Para cada celda, el índice plano de la celda del cauce a la que llega siguiendo D8 (salto de punteros),
    o -1 si termina fuera del cauce (borde del corredor). Las celdas del cauce apuntan a sí mismas.
    """
    n = destino.size
    punt = destino.ravel().astype(np.int64).copy()
    idx = np.arange(n, dtype=np.int64)
    rio_plano = rio.ravel()
    punt[rio_plano] = idx[rio_plano]
    sumidero = n                                   # centinela: fuera del cauce
    punt = np.where(punt < 0, sumidero, punt)
    punt = np.append(punt, sumidero)
    for _ in range(64):
        nuevo = punt[punt]
        if np.array_equal(nuevo, punt):
            break
        punt = nuevo
    salida = punt[:n]
    salida = np.where(salida == sumidero, -1, salida)
    return salida.reshape(destino.shape)


def hand(dem: np.ndarray, cota_rio: np.ndarray, drena: np.ndarray) -> np.ndarray:
    """Altura sobre el drenaje más cercano: cota original de la celda menos la cota del río donde drena; inf si no drena al río."""
    salida = np.full(dem.shape, np.inf, dtype=np.float64)
    ok = drena >= 0
    cotas = cota_rio.ravel()[drena[ok]]
    salida[ok] = dem[ok] - cotas
    return salida


def zona(hand_m: np.ndarray, dist_m: np.ndarray, rio: np.ndarray, umbral_m: float, valido: np.ndarray,
         dist_max_m: float | None = None, min_celdas: int | None = None) -> np.ndarray:
    """
    Máscara de la zona: HAND <= umbral, a menos de dist_max del cauce, dentro del corredor; filtro de
    mayoría 3x3 (quita celdas sueltas), sin manchas ni huecos menores de min_celdas y solo las manchas
    unidas al cauce.
    """
    from scipy.ndimage import binary_fill_holes, label, uniform_filter

    dist_max_m = DIST_MAX_M if dist_max_m is None else dist_max_m
    min_celdas = MIN_CELDAS if min_celdas is None else min_celdas
    m = valido & (hand_m <= umbral_m) & (dist_m <= dist_max_m)
    m |= rio & valido
    suav = uniform_filter(m.astype(np.float32), size=3, mode="constant") * 9.0
    m = (suav >= 4.5) | (rio & valido)
    m = _sin_manchas(m, min_celdas)
    huecos = binary_fill_holes(m) & ~m
    etiquetas, n = label(huecos, structure=np.ones((3, 3)))
    if n:
        tam = np.bincount(etiquetas.ravel())
        chicos = np.flatnonzero(tam < min_celdas)
        chicos = chicos[chicos > 0]
        m |= np.isin(etiquetas, chicos)
    etiquetas, n = label(m, structure=np.ones((3, 3)))
    if n == 0:
        return m
    tocan = np.unique(etiquetas[rio & m])
    tocan = tocan[tocan > 0]
    return np.isin(etiquetas, tocan)


def _sin_manchas(m: np.ndarray, min_celdas: int) -> np.ndarray:
    from scipy.ndimage import label
    etiquetas, n = label(m, structure=np.ones((3, 3)))
    if n == 0:
        return m
    tam = np.bincount(etiquetas.ravel())
    grandes = np.flatnonzero(tam >= min_celdas)
    grandes = grandes[grandes > 0]
    return np.isin(etiquetas, grandes)


# ----------------------------------------------------------------------------- polígonos
def poligonizar(m: np.ndarray, malla: Malla, suavizar_m: float | None = None, simplificar_m: float | None = None):
    """
    Une las celdas de la máscara en polígonos (en metros): cierre y apertura de suavizar_m para quitar
    los escalones de la malla y simplificación a simplificar_m. Devuelve un MultiPolygon (vacío si no hay celdas).
    """
    import shapely

    suavizar_m = SUAVIZAR_M if suavizar_m is None else suavizar_m
    simplificar_m = SIMPLIFICAR_M if simplificar_m is None else simplificar_m
    filas, cols = np.nonzero(m)
    if len(filas) == 0:
        return shapely.MultiPolygon()
    x = malla.x0 + cols * malla.celda
    y = malla.y1 - (filas + 1) * malla.celda
    cajas = shapely.box(x, y, x + malla.celda, y + malla.celda)
    try:
        union = shapely.coverage_union_all(cajas)
    except Exception:  # noqa: BLE001 - shapely vieja o cobertura inválida: la unión general es más lenta pero igual
        union = shapely.unary_union(cajas)
    if suavizar_m > 0:
        union = union.buffer(suavizar_m, join_style="round").buffer(-2 * suavizar_m, join_style="round").buffer(suavizar_m, join_style="round")
    union = shapely.make_valid(union)
    if simplificar_m > 0:
        union = shapely.simplify(union, simplificar_m, preserve_topology=True)
    return como_multipoligono(union)


def como_multipoligono(g):
    import shapely
    if g.is_empty:
        return shapely.MultiPolygon()
    if g.geom_type == "Polygon":
        return shapely.MultiPolygon([g])
    if g.geom_type == "MultiPolygon":
        return g
    polis = [p for p in getattr(g, "geoms", []) if p.geom_type == "Polygon" and not p.is_empty]
    for p in getattr(g, "geoms", []):
        if p.geom_type == "MultiPolygon":
            polis.extend(p.geoms)
    return shapely.MultiPolygon(polis)


def a_wgs84(geom, epsg: int, decimales: int = DECIMALES):
    import shapely
    from pyproj import Transformer

    tr = Transformer.from_crs(epsg, 4326, always_xy=True)

    def f(xy):
        lon, lat = tr.transform(xy[:, 0], xy[:, 1])
        return np.column_stack([np.round(lon, decimales), np.round(lat, decimales)])

    g = shapely.make_valid(shapely.transform(geom, f))
    return como_multipoligono(g)


# ----------------------------------------------------------------------------- cálculo de un río
@dataclass
class ZonaCalculada:
    subtipo: str
    n: int
    umbral_m: float
    area_km2: float
    toca_cauce: bool
    geom_wgs84: object           # shapely MultiPolygon en EPSG:4326


@dataclass
class Resultado:
    rio_ana: str
    centro: tuple[float, float]
    etiqueta: str
    tramo_km: float = 0.0
    corredor_km2: float = 0.0
    teselas: list[str] = field(default_factory=list)
    celdas: tuple[int, int] = (0, 0)
    zonas: list[ZonaCalculada] = field(default_factory=list)
    segundos: float = 0.0
    notas: list[str] = field(default_factory=list)
    descartado: str | None = None
    tramo_wgs84: object = None   # shapely LineString del tramo y Polygon del corredor en EPSG:4326 (para unir tramos)
    corredor_wgs84: object = None
    partes: list[Resultado] = field(default_factory=list)   # con varios tramos: el de cada uno (este es la unión)

    @property
    def ok(self) -> bool:
        return self.descartado is None

    def area(self, subtipo: str) -> float:
        return next((z.area_km2 for z in self.zonas if z.subtipo == subtipo), 0.0)

    @property
    def fraccion_2m(self) -> float:
        return self.area("bajo_2m") / self.corredor_km2 if self.corredor_km2 else 0.0


def controlar(r: Resultado, max_fraccion: float = MAX_FRACCION_2M) -> Resultado:
    """Control de calidad: zona vacía, zona que no toca el cauce o zona de 2 m demasiado grande descartan el río."""
    if not r.zonas or r.area("bajo_2m") <= 0:
        r.descartado = "el relieve no deja ninguna zona baja junto al cauce (valle encajonado o trazo lejos del río)"
    elif not all(z.toca_cauce for z in r.zonas):
        r.descartado = "alguna zona no toca el cauce"
    elif r.fraccion_2m > max_fraccion:
        r.descartado = (f"la zona de 2 m cubre el {r.fraccion_2m:.0%} del corredor (más del {max_fraccion:.0%}): "
                        "terreno muy plano, el relieve no distingue nada")
    return r


def calcular(rio_ana: str, fc: dict, centro: tuple[float, float], etiqueta: str, dem_dir: Path,
             tramo_km: float = TRAMO_KM, descargar=None) -> Resultado:
    """Todo el método para un río. centro es (lat, lon)."""
    import shapely
    from pyproj import Transformer
    from scipy.ndimage import distance_transform_edt

    t0 = time.perf_counter()
    r = Resultado(rio_ana=rio_ana, centro=centro, etiqueta=etiqueta)
    lineas = lineas_del_cauce(fc)
    if not lineas:
        r.descartado = "el archivo del cauce no trae líneas"
        return r
    epsg = epsg_utm(centro[1])
    a_m = Transformer.from_crs(4326, epsg, always_xy=True)
    a_geo = Transformer.from_crs(epsg, 4326, always_xy=True)
    lineas_m = [list(zip(*a_m.transform([p[0] for p in l], [p[1] for p in l]))) for l in lineas]
    cx, cy = a_m.transform(centro[1], centro[0])
    tramo, todo = tramo_util(lineas_m, (cx, cy), tramo_km * 1000)
    lejos = todo.distance(shapely.Point(cx, cy))
    if lejos > DIST_CENTRO_MAX_M:
        r.descartado = (f"el centro queda a {lejos / 1000:.1f} km del trazo de ANA (más de {DIST_CENTRO_MAX_M / 1000:g} km): "
                        f"el tramo no pasaría por {etiqueta}")
        return r
    r.tramo_km = round(tramo.length / 1000, 1)
    corredor = tramo.buffer(CORREDOR_M)
    r.corredor_km2 = round(corredor.area / 1e6, 1)
    r.tramo_wgs84 = shapely.transform(tramo, lambda xy: np.column_stack(a_geo.transform(xy[:, 0], xy[:, 1])))
    r.corredor_wgs84 = shapely.transform(corredor, lambda xy: np.column_stack(a_geo.transform(xy[:, 0], xy[:, 1])))
    cauce_cerca = todo.intersection(corredor.buffer(CELDA_M))
    malla = malla_para(corredor.bounds, epsg)
    r.celdas = (malla.ny, malla.nx)
    log.info("%s: tramo de %.1f km, corredor %.0f km2, malla %d x %d", rio_ana, r.tramo_km, r.corredor_km2, malla.ny, malla.nx)

    # relieve y lagos (la máscara de agua de cada tesela, en su misma malla)
    xs, ys = malla.centros()
    lons, lats = a_geo.transform(xs, ys)
    r.teselas = teselas_para(float(lats.min()), float(lats.max()), float(lons.min()), float(lons.max()))
    teselas = [leer_tesela(descargar_tesela(n, dem_dir, descargar)) for n in r.teselas]
    dem = muestrear(teselas, lats, lons).astype(np.float64)
    del teselas
    agua = [leer_tesela(descargar_agua(n, dem_dir, descargar), np.uint8) for n in r.teselas]
    lago = muestrear(agua, lats, lons, orden=0) == LAGO_WBM
    del agua, xs, ys, lons, lats
    sin_dato = ~np.isfinite(dem)
    if sin_dato.any():
        r.notas.append(f"{int(sin_dato.sum())} celdas sin cota en el modelo")
    dem = np.where(sin_dato, np.inf, dem)

    # corredor, cauce y cota del río
    valido = rasterizar_poligono(corredor, malla) & ~sin_dato
    rio, orden = rasterizar_lineas(cauce_cerca, malla)
    _, orden_tramo = rasterizar_lineas(tramo, malla)
    rio &= valido
    if not rio.any():
        r.descartado = "el cauce no cae dentro del corredor"
        return r
    cota_rio = cota_del_rio(dem, rio, [o for o in orden_tramo if rio[o]])
    sin_cota = rio & ~np.isfinite(cota_rio)
    if sin_cota.any():
        cota_rio[sin_cota] = dem[sin_cota]
    dem_quemado = dem.copy()
    dem_quemado[rio] = cota_rio[rio] - QUEMA_M

    # hidrología
    borde = valido & ~_erosionar(valido)
    relleno = rellenar(dem_quemado, rio | borde, valido)
    destino = direccion_d8(relleno, malla.celda)
    drena = drenaje(destino, rio)
    h = hand(dem, cota_rio, drena)
    dist = distance_transform_edt(~rio) * malla.celda

    # zonas (en tierra: el mar no es zona aunque quede a menos de 2 m del río en la boca, ni los lagos y
    # embalses, que el modelo deja planos a la cota de su espejo)
    tierra = valido & (dem > COTA_MAR_M) & ~lago
    if (lago & valido).any():
        log.info("%s: %.2f km2 de lago o embalse en el corredor, fuera de la zona", rio_ana,
                 float((lago & valido).sum()) * malla.celda ** 2 / 1e6)
    r.zonas = []
    for subtipo, umbral, n in UMBRALES:
        m = zona(h, dist, rio, umbral, tierra)
        poli = poligonizar(m, malla)
        area = poli.area / 1e6
        toca = (not poli.is_empty) and poli.intersects(cauce_cerca.buffer(1.5 * malla.celda))
        r.zonas.append(ZonaCalculada(subtipo=subtipo, n=n, umbral_m=umbral, area_km2=round(area, 3), toca_cauce=toca,
                                     geom_wgs84=a_wgs84(poli, epsg) if not poli.is_empty else shapely.MultiPolygon()))
    r.segundos = round(time.perf_counter() - t0, 1)
    return controlar(r)


def rasterizar_poligono(poligono, malla: Malla) -> np.ndarray:
    """Celdas cuyo centro cae dentro del polígono (shapely vectorizado)."""
    import shapely
    xs, ys = malla.centros()
    puntos = shapely.points(xs.ravel(), ys.ravel())
    return shapely.contains(poligono, puntos).reshape(malla.ny, malla.nx)


def _erosionar(m: np.ndarray) -> np.ndarray:
    from scipy.ndimage import binary_erosion
    return binary_erosion(m, structure=np.ones((3, 3)), border_value=0)


# ----------------------------------------------------------------------------- varios tramos
def tramos_de(rio_ana: str) -> list[tuple[tuple[float, float], str]]:
    """Los tramos (centro, etiqueta) del río en TRAMOS, en orden; [] si no está."""
    cfg = TRAMOS.get(rio_ana)
    if not cfg:
        return []
    lista = cfg if isinstance(cfg, list) else [cfg]
    return [(tuple(t["centro"]), t.get("etiqueta") or "la estación de ANA") for t in lista if t.get("centro")]


def calcular_rio(rio_ana: str, fc: dict, tramos: list[tuple[tuple[float, float], str]], dem_dir: Path,
                 tramo_km: float = TRAMO_KM, descargar=None) -> Resultado:
    """
    El río con uno o varios tramos (centro, etiqueta). Con uno es calcular() tal cual; con varios, cada
    tramo se calcula aparte (uno a la vez: la memoria de un tramo se suelta antes del siguiente) y se unen.
    """
    if len(tramos) == 1:
        centro, etiqueta = tramos[0]
        return calcular(rio_ana, fc, centro, etiqueta, dem_dir, tramo_km, descargar)
    partes = []
    for centro, etiqueta in tramos:
        p = calcular(rio_ana, fc, centro, etiqueta, dem_dir, tramo_km, descargar)
        log.info("%s, tramo de %s: %s", rio_ana, etiqueta, "hecho" if p.ok else f"descartado ({p.descartado})")
        partes.append(p)
    return unir(rio_ana, partes)


def unir(rio_ana: str, partes: list[Resultado]) -> Resultado:
    """
    Las zonas de un río con varios tramos: la unión, por umbral, de las de los tramos que pasaron el
    control (una zona bajo_2m y una bajo_3m, como espera cargar_cauces_zonas.py). Cada tramo tiene su
    propia malla UTM, así que la unión se hace en grados (a DECIMALES) y las áreas, los km y la fracción
    del corredor se miden sobre el elipsoide; donde dos tramos se pisan cuenta una vez. Un tramo que no
    pasó queda fuera con su motivo (en r.partes, que van al índice); si no pasa ninguno, el río queda
    descartado.
    """
    import shapely

    buenos = [p for p in partes if p.ok]
    r = Resultado(rio_ana=rio_ana, centro=partes[0].centro, etiqueta=partes[0].etiqueta, partes=partes)
    r.teselas = list(dict.fromkeys(t for p in partes for t in p.teselas))
    r.segundos = round(sum(p.segundos for p in partes), 1)
    if not buenos:
        r.descartado = "ningún tramo pasó el control (" + "; ".join(f"{p.etiqueta}: {p.descartado}" for p in partes) + ")"
        return r
    r.notas = [f"tramo de {p.etiqueta}: {n}" for p in buenos for n in p.notas]
    grilla = 10.0 ** -DECIMALES
    r.tramo_km = round(longitud_geodesica_km(shapely.union_all([p.tramo_wgs84 for p in buenos], grid_size=grilla / 100)), 1)
    r.corredor_km2 = round(area_geodesica_km2(shapely.union_all([p.corredor_wgs84 for p in buenos])), 1)
    for subtipo, umbral, n in UMBRALES:
        de_los_tramos = [z for p in buenos for z in p.zonas if z.subtipo == subtipo]
        geoms = [z.geom_wgs84 for z in de_los_tramos if not z.geom_wgs84.is_empty]
        union = _redondear(shapely.union_all(geoms, grid_size=grilla)) if geoms else shapely.MultiPolygon()
        r.zonas.append(ZonaCalculada(subtipo=subtipo, n=n, umbral_m=umbral, area_km2=round(area_geodesica_km2(union), 3),
                                     toca_cauce=bool(de_los_tramos) and all(z.toca_cauce for z in de_los_tramos),
                                     geom_wgs84=union))
    return controlar(r)


def _redondear(g, decimales: int = DECIMALES):
    """MultiPolygon con las coordenadas a 'decimales' (como a_wgs84) y válido."""
    import shapely
    return como_multipoligono(shapely.make_valid(shapely.transform(g, lambda xy: np.round(xy, decimales))))


def area_geodesica_km2(geom) -> float:
    """Área en km2 de un Polygon o MultiPolygon en grados (EPSG:4326), sobre el elipsoide WGS84."""
    from pyproj import Geod
    from shapely.geometry.polygon import orient

    geod = Geod(ellps="WGS84")
    polis = [geom] if geom.geom_type == "Polygon" else [p for p in getattr(geom, "geoms", []) if p.geom_type == "Polygon"]
    return sum(abs(geod.geometry_area_perimeter(orient(p, 1.0))[0]) for p in polis if not p.is_empty) / 1e6


def longitud_geodesica_km(geom) -> float:
    """Largo en km de líneas en grados (EPSG:4326), sobre el elipsoide WGS84."""
    from pyproj import Geod
    return Geod(ellps="WGS84").geometry_length(geom) / 1000 if not geom.is_empty else 0.0


# ----------------------------------------------------------------------------- salida
def _alrededor(p: Resultado) -> str:
    """'de 17,8 km alrededor de la ciudad de...': coma decimal y 'del' por 'de el' (El Carmen, nombre propio, no)."""
    km = f"{p.tramo_km:g}".replace(".", ",")
    return f"de {km} km alrededor " + (f"del {p.etiqueta[3:]}" if p.etiqueta.startswith("el ") else f"de {p.etiqueta}")


def metodo(r: Resultado) -> str:
    """
    El texto del método; con varios tramos nombra los que entraron en la unión ("tramos de 60 km alrededor de A y de
    60 km alrededor de B"). Sin punto final: la web lo muestra como "Método: <texto>.".
    """
    tramos = [p for p in r.partes if p.ok] if r.partes else [r]
    partes = [_alrededor(p) for p in tramos]
    texto = partes[0] if len(partes) == 1 else ", ".join(partes[:-1]) + " y " + partes[-1]
    return (f"HAND sobre Copernicus GLO-30, umbral ~2 m / ~3 m, {'tramo' if len(partes) == 1 else 'tramos'} {texto}. "
            f"Trazo de ANA grabado en el relieve (30 m), relleno de depresiones y D8; solo celdas que drenan al río, "
            f"a menos de 1,5 km y unidas al cauce; suavizado")


def feature(r: Resultado, z: ZonaCalculada) -> dict:
    import shapely
    return {
        "type": "Feature",
        "properties": {
            "clave": f"{r.rio_ana}:relieve:{z.n}",
            "rio_ana": r.rio_ana,
            "subtipo": z.subtipo,
            "area_km2": z.area_km2,
            "metodo": metodo(r),
            "fuente": FUENTE,
            "licencia": LICENCIA,
            "atribucion": ATRIBUCION,
            "fecha_fuente": FECHA_FUENTE,
            "nota": NOTA_ESTIMACION + ("" if not r.notas else " " + "; ".join(r.notas) + "."),
        },
        "geometry": json.loads(shapely.to_geojson(z.geom_wgs84)),
    }


def resumen_tramo(p: Resultado) -> dict:
    """Lo que se guarda de cada tramo de un río con varios (en la colección y en _indice.json)."""
    return {
        "centro": {"lat": p.centro[0], "lon": p.centro[1], "etiqueta": p.etiqueta},
        "estado": "hecho" if p.ok else "descartado", "motivo": p.descartado,
        "tramo_km": p.tramo_km, "corredor_km2": p.corredor_km2,
        "km2": {z.subtipo: z.area_km2 for z in p.zonas}, "fraccion_2m": round(p.fraccion_2m, 3),
        "segundos": p.segundos, "teselas": p.teselas, "notas": p.notas,
    }


def coleccion(r: Resultado) -> dict:
    fc = {
        "type": "FeatureCollection",
        "rio_ana": r.rio_ana,
        "centro": {"lat": r.centro[0], "lon": r.centro[1], "etiqueta": r.etiqueta},
        "tramo_km": r.tramo_km, "corredor_km2": r.corredor_km2, "celda_m": CELDA_M,
        "teselas": r.teselas, "segundos": r.segundos,
        "descartado": r.descartado,
        "generado_en": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "features": [feature(r, z) for z in r.zonas],
    }
    if r.partes:   # varios tramos: 'centro' es el primero y aquí van todos (los descartados con su motivo)
        fc["tramos"] = [resumen_tramo(p) for p in r.partes]
    return fc


def escribir(r: Resultado, carpeta: Path) -> Path:
    carpeta.mkdir(parents=True, exist_ok=True)
    ruta = carpeta / f"{r.rio_ana}.geojson"
    ruta.write_text(json.dumps(coleccion(r), ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    return ruta


def anotar_indice(carpeta: Path, r: Resultado) -> None:
    """Resumen por río en <carpeta>/_indice.json (se actualiza la entrada del río, las demás se conservan)."""
    carpeta.mkdir(parents=True, exist_ok=True)
    ruta = carpeta / INDICE
    indice = json.loads(ruta.read_text(encoding="utf-8")) if ruta.is_file() else {}
    indice[r.rio_ana] = {
        "estado": "hecho" if r.ok else "descartado", "motivo": r.descartado,
        "centro": {"lat": r.centro[0], "lon": r.centro[1], "etiqueta": r.etiqueta},
        "tramo_km": r.tramo_km, "corredor_km2": r.corredor_km2,
        "km2": {z.subtipo: z.area_km2 for z in r.zonas}, "fraccion_2m": round(r.fraccion_2m, 3),
        "segundos": r.segundos, "teselas": r.teselas, "notas": r.notas, "fecha": date.today().isoformat(),
    }
    if r.partes:
        indice[r.rio_ana]["tramos"] = [resumen_tramo(p) for p in r.partes]
    # newline: el mismo archivo en Windows que en Linux (sin esto, Windows lo escribe con CRLF)
    ruta.write_text(json.dumps(dict(sorted(indice.items())), ensure_ascii=False, indent=1), encoding="utf-8", newline="\n")


def linea_resumen(r: Resultado) -> str:
    """Una línea por río; con varios tramos, además una por tramo."""
    if r.descartado and not r.zonas:
        linea = f"{r.rio_ana}: DESCARTADO ({r.descartado})"
    else:
        areas = ", ".join(f"{z.subtipo} {z.area_km2:.2f} km2" for z in r.zonas)
        estado = "hecho" if r.ok else f"DESCARTADO ({r.descartado})"
        linea = (f"{r.rio_ana}: {estado}; {'tramo' if not r.partes else f'{len(r.partes)} tramos,'} {r.tramo_km:g} km, "
                 f"corredor {r.corredor_km2:g} km2, {areas}, 2 m = {r.fraccion_2m:.0%} del corredor, {r.segundos:g} s, "
                 f"teselas {len(r.teselas)}")
    for p in r.partes:
        linea += "\n  - " + linea_resumen(p).replace(f"{p.rio_ana}: ", f"{p.etiqueta}: ", 1)
    return linea


def visor_html(r: Resultado, fc_cauce: dict, ruta: Path) -> Path:
    """Página suelta con Leaflet para mirar la zona, el cauce y el centro de cada tramo (misma idea que visor_geojson.html, sin subir archivos)."""
    import html as html_std

    zonas = json.dumps(coleccion(r), ensure_ascii=False)
    cauce = json.dumps({"type": "FeatureCollection", "features": [
        {"type": "Feature", "properties": {}, "geometry": {"type": "MultiLineString", "coordinates": lineas_del_cauce(fc_cauce)}}]})
    centros = json.dumps([[p.centro[0], p.centro[1], p.etiqueta + ("" if p.ok else " (descartado)")] for p in (r.partes or [r])],
                         ensure_ascii=False)
    nota = html_std.escape(linea_resumen(r)).replace("\n", "<br>")
    html = f"""<!DOCTYPE html><html lang="es"><head><meta charset="UTF-8"><title>Zonas {r.rio_ana}</title>
<link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css">
<style>html,body,#map{{height:100%;margin:0}} .nota{{position:absolute;top:8px;left:50px;z-index:1000;background:#fff;padding:6px 10px;font:13px system-ui}}</style>
</head><body><div class="nota">{nota}</div><div id="map"></div>
<script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script>
<script>
const map = L.map('map');
L.tileLayer('https://{{s}}.tile.openstreetmap.org/{{z}}/{{x}}/{{y}}.png', {{attribution: '&copy; OpenStreetMap'}}).addTo(map);
const zonas = {zonas};
const cauce = {cauce};
const capa = L.geoJSON(zonas, {{style: f => f.properties.subtipo === 'bajo_2m'
  ? {{color: '#b91c1c', weight: 1, fillColor: '#ef4444', fillOpacity: 0.45}}
  : {{color: '#1d4ed8', weight: 1, fillColor: '#60a5fa', fillOpacity: 0.3}}}}).addTo(map);
L.geoJSON(cauce, {{style: {{color: '#0f172a', weight: 2}}}}).addTo(map);
for (const [lat, lon, etiqueta] of {centros}) L.circleMarker([lat, lon], {{radius: 6, color: '#111827', weight: 2, fillColor: '#facc15', fillOpacity: 1}}).bindTooltip(etiqueta).addTo(map);
function encuadrar() {{ map.invalidateSize(); if (capa.getLayers().length) map.fitBounds(capa.getBounds()); else map.setView([{r.centro[0]}, {r.centro[1]}], 11); }}
encuadrar(); setTimeout(encuadrar, 500);
</script></body></html>"""
    ruta.write_text(html, encoding="utf-8")
    return ruta


# ----------------------------------------------------------------------------- main
def tramos_pedidos(rio_ana: str, centros: list[str], etiquetas: list[str]) -> list[tuple[tuple[float, float], str]]:
    """
    Los tramos de la línea de comandos: cada --centro con la --etiqueta del mismo orden (sin etiqueta, la
    del primer tramo de TRAMOS o 'la estación de ANA'); sin --centro, los de TRAMOS, y una sola --etiqueta
    renombra el tramo de un río que tiene uno. Lanza ValueError si no se puede armar.
    """
    de_tramos = tramos_de(rio_ana)
    if centros:
        if len(etiquetas) > len(centros):
            raise ValueError("hay más --etiqueta que --centro")
        por_defecto = de_tramos[0][1] if de_tramos else "la estación de ANA"
        tramos = []
        for i, texto in enumerate(centros):
            try:
                lat, lon = (float(v) for v in texto.split(","))
            except ValueError:
                raise ValueError(f"--centro {texto!r}: debe ser LAT,LON") from None
            tramos.append(((lat, lon), etiquetas[i] if i < len(etiquetas) else por_defecto))
        return tramos
    if not de_tramos:
        raise ValueError("no está en TRAMOS; da --centro=LAT,LON (la estación de ANA o la ciudad que cruza)")
    if etiquetas:
        if len(etiquetas) > 1 or len(de_tramos) > 1:
            raise ValueError("con varios tramos, da un --centro por cada --etiqueta")
        return [(de_tramos[0][0], etiquetas[0])]
    return de_tramos


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="Zonas que podrían inundarse junto a los ríos del país, estimadas con el relieve (HAND).")
    ap.add_argument("--rio", action="append", default=[], help="rio_ana (archivo backend/data/cauces/<rio>.geojson); se puede repetir")
    ap.add_argument("--todos", action="store_true", help="todos los ríos de TRAMOS, en orden de prioridad")
    ap.add_argument("--centro", action="append", default=[], metavar="LAT,LON",
                    help="centro del tramo, escrito --centro=LAT,LON (solo con un --rio); se repite para varios tramos")
    ap.add_argument("--etiqueta", action="append", default=[], help="cómo se llama el centro en el método; una por --centro")
    ap.add_argument("--tramo-km", type=float, default=TRAMO_KM, metavar="KM")
    ap.add_argument("--dem-dir", type=Path, required=True, metavar="DIR", help="carpeta de las teselas y sus máscaras de agua (fuera del repo)")
    ap.add_argument("--cauces", type=Path, default=CAUCES, metavar="DIR")
    ap.add_argument("--salida", type=Path, default=SALIDA, metavar="DIR")
    ap.add_argument("--descartes", type=Path, default=None, metavar="DIR", help="dónde dejar los GeoJSON descartados")
    ap.add_argument("--visor", action="store_true", help="escribe <salida>/_visor_<rio>.html para revisar")
    ap.add_argument("--visores", type=Path, default=None, metavar="DIR",
                    help="con --visor, carpeta de las páginas (por defecto la de salida, o la de descartes si no pasa)")
    args = ap.parse_args(argv)
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(message)s")
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")

    rios = list(args.rio) + (list(TRAMOS) if args.todos else [])
    if not rios:
        ap.error("di --rio NOMBRE o --todos")
    if args.centro and len(rios) != 1:
        ap.error("--centro es para un solo río")

    salida_total = 0
    for rio_ana in rios:
        if rio_ana in DESCARTADOS and not args.centro:
            r = Resultado(rio_ana=rio_ana, centro=(0.0, 0.0), etiqueta="", descartado=DESCARTADOS[rio_ana])
            anotar_indice(args.salida, r)
            print(linea_resumen(r), flush=True)
            viejo = args.salida / f"{rio_ana}.geojson"
            if viejo.is_file():     # cargar_cauces_zonas lo cargaría
                log.warning("%s: queda el archivo anterior %s; bórralo a mano si ya no vale", rio_ana, viejo)
            continue
        try:
            fc = leer_cauce(rio_ana, args.cauces)
        except FileNotFoundError as e:
            log.error("%s", e)
            salida_total = 1
            continue
        try:
            tramos = tramos_pedidos(rio_ana, args.centro, args.etiqueta)
        except ValueError as e:
            log.error("%s: %s", rio_ana, e)
            salida_total = 1
            continue
        try:
            r = calcular_rio(rio_ana, fc, tramos, args.dem_dir, args.tramo_km)
        except (OSError, ValueError) as e:
            log.error("%s: no se pudo calcular: %s", rio_ana, e)
            salida_total = 1
            continue
        print(linea_resumen(r), flush=True)
        anotar_indice(args.salida, r)
        if r.ok:
            ruta = escribir(r, args.salida)
        else:
            ruta = escribir(r, args.descartes) if args.descartes else None
            viejo = args.salida / f"{rio_ana}.geojson"
            if viejo.is_file():
                log.warning("%s: queda el archivo anterior %s; bórralo a mano si ya no vale", rio_ana, viejo)
        if ruta:
            log.info("%s: %s (%d KB)", rio_ana, ruta, ruta.stat().st_size // 1024)
        if args.visor:
            carpeta = args.visores or (args.salida if r.ok else (args.descartes or args.salida))
            carpeta.mkdir(parents=True, exist_ok=True)
            visor_html(r, fc, carpeta / f"_visor_{rio_ana}.html")
    return salida_total


if __name__ == "__main__":
    sys.exit(main())
