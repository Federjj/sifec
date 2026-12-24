"""
Relevo comunitario de ANA: tarea 'ana_comunidad' (Celery 'backend.celery_app.ana_comunidad'), que pasa a
lectura_caudal los caudales de ANA que mandan los teléfonos con la app SIFEC. No sale a la red.

Por qué: snirh.ana.gob.pe solo atiende conexiones desde el Perú. El worker, en Railway (EE. UU.), no la
lee desde el 02-12-2026, y el relevo 'ana' (relevo_ana.py) necesita un worker en el Perú prendido todo el
día. Los teléfonos con la app SIFEC sí llegan a ANA (la leen para su propia pantalla) y le mandan a la base
cada reporte que leyeron, con la RPC public.relevo_ana (migración 20261222220000_relevo_ana_comunidad.sql):
de cada estación conocida (privado.ana_estacion), la fila más nueva del envío queda como un voto de su
origen en privado.relevo_ana_voto (solo el valor y la tendencia, con la red del origen, cuándo llegó y
cuándo la volvió a mandar como la más nueva: visto), y cada envío aceptado, en privado.relevo_ana_envio.
Origen y red son 8 y 16 bits de un hash de la IP y de su /24 (o /48) con una sal por fecha (la IP no se
guarda). Cada origen suma a lo más una hora nueva por estación en cada hora de reloj y su red, tres; una
red vota un solo valor por hora. Lo demás que llega de una estación conocida (esas horas de más, otro valor
para una hora que su red ya votó, una fila ilegible, otros umbrales o los votos que no entraron por un
límite) queda como visto en privado.relevo_ana_vista: de cada origen y estación, la hora más nueva que
mandó y cuándo. Nada de eso se muestra tal cual: esta tarea pasa a lectura_caudal solo lo que decide la
regla.

La regla (todo se cuenta por redes distintas, no por orígenes: dos teléfonos de la misma red son una). Basta
un teléfono: lo que manda una sola red (CONSENSO_MIN) se usa en la vuelta siguiente. Dos redes (RESPALDO_MIN)
hacen falta solo para lo que no debe decidir una sola: contradecir lo que mandó otra, ganarle en la misma hora,
bajar en el acto la alerta que levantó un solo teléfono, dejar una estación sin dato por otros umbrales y avisar
con una notificación que un río subió (push.py).
  - Una lectura es (fecha, estación, río, hora) y una forma de mandarla, su valor y su tendencia. De sus formas
    cuentan (son las fuertes) las que mandaron RESPALDO_MIN redes o más y, si no hay ninguna, las de una sola red
    que no tienen RESPALDO_MIN redes en contra: primero la que deja más alta a la estación y, entre iguales, la
    que llegó al último (ANA corrigió el valor). Con dos formas de RESPALDO_MIN redes o más la lectura está en
    disputa ('valor'). confirmada_en: cuándo llegó la forma por primera vez (la CONSENSO_MIN-ésima red).
  - En contra de una forma (contra) está cada red que, pasados MARGEN_OMISION_MIN minutos desde que se
    confirmó, mandó el reporte de esa fecha (con filas que calzaron, o vacío: "[]") sin haber visto la
    estación a esa hora o después: ANA no publica esa hora, o la publicó con otro valor. Se mira cada
    origen por su lado (un choque de hashes no le quita a nadie su voto en contra), con lo más nuevo que vio
    de la estación (la hora más nueva y la última vez, de sus votos y de lo visto). Con RESPALDO_MIN redes en
    contra, una forma de RESPALDO_MIN redes o más queda en disputa ('omision') y la de una sola red deja de
    contar, como si no la hubiera mandado. Lo mismo sin esperar el margen es contra_ya. En pie (_en_pie): con
    menos de RESPALDO_MIN redes en contra, ya o pasado el margen.
  - Madura: sin disputa, con MADURA_MIN minutos desde que se confirmó y menos redes en contra que las que la
    mandaron, a lo más una (con una sola red, una en contra es un empate y no madura). En ese tiempo cada red
    honesta que sigue mandando (la app manda el reporte de hoy cada hora mientras está abierta: el contrato con
    la app, abajo, y REENVIO_MIN) tuvo al menos un envío después del margen para contradecirla, más una vuelta
    de esta tarea. Una lectura de ayer madura solo si maduró antes de la medianoche: después los teléfonos ya
    mandan el de hoy y casi nadie la vería para contradecirla. Al día (_al_tanto): de hoy, mandada por
    RESPALDO_MIN redes, en pie y con menos de RESPALDO_MIN redes pendientes (las que mandaron el reporte de hoy
    desde VENTANA_HOY_MIN minutos antes de confirmarse, antes o después, sin votarla así): las redes que venían
    mandando la vieron igual, salvo a lo más una.
  - Cada estación se decide sola (decidir), con las lecturas de ayer y hoy, la más nueva que ya tiene con valor
    en lectura_caudal (la guardada: de ANA directo o de este relevo; SQL_GUARDADAS) y su alerta de río de ahora
    (SQL_NIVELES). Su madura más nueva es la lectura sin disputa y madura más nueva que trae valor (si ninguna
    madura trae valor, la madura más nueva: como en la ingesta, una lectura sin dato no pisa una con dato).
      * Sube en el acto: si alguna forma fuerte con menos de RESPALDO_MIN redes en contra, de la madura más
        nueva en adelante (entre todas sus lecturas, también las anteriores a una guardada de este relevo que no
        maduró ni está al día: una lectura inventada a una hora más nueva no tapa una crecida real) y de las
        últimas VENTANA_SUBIDA_H horas de la estación, la deja en alerta o emergencia por sobre su alerta de
        ahora, se aplica la más alta (entre iguales, la más nueva): su alerta reemplaza las de la estación y la
        lectura se escribe si no está en disputa por valor. Vale aunque haya una hora más nueva más baja o en
        disputa, y aunque la forma esté en disputa por valor: dos redes que mandan otro valor no frenan una
        crecida (a lo más, una falsa alarma).
      * Si no sube, cuenta lo que no es anterior a la guardada: se escribe y la estación se re-evalúa (con
        valor) como en la ingesta la más nueva entre las maduras y las que están en pie y la dejan en el mismo
        nivel de ahora (también si no tenía lectura desde ayer: con un teléfono deja de estar "sin datos");
        salvo que una forma fuerte de una lectura más nueva (en disputa o con redes en contra, da igual) la deje
        más alta: entonces espera. Lo que baja de nivel (de emergencia a alerta, de alerta a normal o a nivel
        bajo, cualquier cambio que borre o baje su alerta) solo va maduro o, si la alerta de ahora la levantó un
        solo teléfono (guardar.DETALLE_UN_TELEFONO), en el acto cuando lo mandan RESPALDO_MIN redes y está en
        pie: lo que dijo uno lo corrigen dos.
      * Si no tiene ninguna, o una lectura más nueva la deja más alta, la estación espera (conservar): ni su
        lectura ni su alerta se tocan, y su alerta tampoco se borra por vieja.
  - Cada alerta dice quién la respalda (_respaldada): guardar.DETALLE_COMUNIDAD si esa lectura, u otra igual de
    alta de las VENTANA_SUBIDA_H horas anteriores, la mandaron RESPALDO_MIN redes o ya maduró; si no,
    guardar.DETALLE_UN_TELEFONO. En la web y en la app se ve igual (con el detalle que lo dice), pero la
    notificación de esa subida espera a que la respalden (titular.py nivel_confirmado, push.py nivel_para_avisar):
    la RPC es pública y un dato inventado no debe despertar a toda una ciudad.
  - Una lectura en disputa, o de una sola red con RESPALDO_MIN redes en contra, que esta tarea ya había escrito
    se deshace (SQL_DESHACER): queda sin valor ('s.d.'), solo las del relevo comunitario
    (lectura_caudal.origen = 'comunidad'), nunca una de ANA directo. Deshacerla no borra su alerta: la quita o
    la cambia la lectura que decida la estación, con la misma regla (en esa misma corrida, si la levantó un solo
    teléfono y dos redes mandan algo más bajo).
  - Los nombres, el departamento, la provincia, la unidad, los umbrales y las coordenadas son los de
    privado.ana_estacion: lo que mandan los teléfonos no cambia nada de una estación (los umbrales los
    pone al día ANA directo, SQL_ESTACIONES, o una persona). Si en la ventana de hoy RESPALDO_MIN redes
    mandan otros umbrales para una estación (ANA pudo cambiárselos, o los inventa alguien: SIFEC no lo puede
    comprobar; la RPC no vota esas filas, quedan como vistas), la estación espera (solo sube en el acto; su
    alerta no se borra por vieja), su lectura más nueva de este relevo queda sin dato (SQL_SIN_DATO) y la
    falla 'umbrales' la nombra en el latido 'ana_comunidad' hasta que alguien la revise (el titular y la web
    lo dicen). Si la tarea se salta, no: ANA directo pone sus umbrales al día.
  - Si la pasada "respondió" se decide como en la ingesta (recolectar.recolectar_ana_comunidad, con
    recolectar._caudal y los reportes de confirmar: de cada estación, su lectura decidida más nueva de cada
    fecha si está confirmada; si la más nueva está en disputa, fuera de todas las fechas). El reporte de una
    fecha cuenta como respondido si lo mandaron, con filas que calzaron, CONSENSO_MIN redes o más: el de
    ayer, en cualquier momento (sigue en el buzón hasta la purga); el de hoy, en los últimos VENTANA_HOY_MIN
    minutos, o vacío ("[]": de madrugada ANA todavía no trae nada de hoy) de una red que en los
    VENTANA_HOY_MIN minutos anteriores también mandó el de ayer con filas que calzaron (la RPC lo anota:
    con_ayer). Si no, esa fecha cuenta como un pedido a ANA que falló ('ana:<fecha>'). Si CONSENSO_MIN redes
    o más mandaron con valor recolectar.MIN_ESTACIONES_ANA estaciones o más (SQL_MANDADAS) pero se confirmaron
    menos, también falla ('ana:<fecha>:sin_consenso'). Con el buzón lleno (la
    cuenta de la RPC en TECHO_BYTES o TECHO_ENVIOS, o rechazos 'lleno' en los últimos VENTANA_HOY_MIN
    minutos; se lee antes de decidir) la pasada cuenta como no respondida: la RPC guarda esos envíos sin sus
    votos ni lo visto (con el techo de envíos, ni el envío), así que no confirman nada nuevo y contradicen lo
    más nuevo (disputa y "sin datos"). Con la pasada respondida se aplica toda la regla y se borran las
    alertas que no se refrescan en guardar.SIN_DATOS_HORAS (menos las de las estaciones que esperan); si no,
    solo las subidas en el acto, sin borrar nada por viejo, y el latido 'ana' no se escribe. También sin
    respuesta, la alerta de un solo teléfono cuya lectura maduró se vuelve a escribir igual, ya respaldada: si
    ese teléfono mandó una crecida y cerró la app, su notificación sale cuando nadie la contradijo.

El contrato con la app (lo que esta regla necesita de ella; el mismo texto en la cabecera de la migración, en
el comment on function de relevo_ana y en REENVIO_MIN):
  1. La app lee el reporte de ANA de hoy y lo manda mientras está abierta y en pantalla: al abrir y después
     cada hora (no antes de 50 min desde su último envío de esa fecha), aunque no haya cambiado y aunque el
     servidor ya tenga datos al día por los teléfonos. Solo deja de leer para el relevo si ANA directo (el
     latido 'ana') está al día: un latido 'ana' sin fuente 'comunidad' y sin fallas, o uno 'ingesta', con
     caudal y de los últimos 90 min (lo que hace saltar a la tarea ana_comunidad).
  2. Antes del de hoy manda el de ayer si el de hoy viene vacío ("[]") o si no mandó el de ayer en las
     últimas 6 h.
  3. Como mucho 6 envíos por hora por teléfono, con p_version = la versión de la app. Un rechazo no se
     reintenta en esa hora.
  4. Con la app cerrada no manda nada (un relevo en segundo plano es una decisión abierta).

Lo que queda (riesgo aceptado: hasta el 23-12-2026 hacían falta dos redes y casi nunca coincidían dos teléfonos):
  - Un solo teléfono de quien inventa (basta un POST a la RPC desde una IP del Perú, con las coordenadas y los
    umbrales de una estación real) puede causar una falsa alarma: la subida se escribe en la vuelta siguiente y
    se ve en la web y en la app, con el detalle de un solo teléfono y sin notificación. Se corrige en el acto
    cuando RESPALDO_MIN redes mandan esa hora, o una más nueva, más baja (también si la contradicen por omisión);
    con un solo teléfono honesto, cuando madura su lectura; y quien siga inventando horas nuevas la sostiene.
  - También puede cambiar el valor que se muestra de una estación sin alerta, o sacarla de "sin datos" con una
    lectura normal, hasta la próxima hora que mande un teléfono honesto o hasta que RESPALDO_MIN redes lo
    contradigan. Y bajar o borrar una alerta si en MADURA_MIN minutos ninguna otra red manda ese reporte: la
    regla no lo puede distinguir de un relevo honesto con un solo teléfono. Es el riesgo del diseño.
  - Con dos redes (una persona con Wi-Fi y datos móviles las tiene) puede además soltar la notificación de una
    falsa alarma, dejar lecturas reales en disputa (quedan sin dato), hacer esperar a una estación o mandar otros
    umbrales para dejarla sin dato.
  - Con la app cerrada no se manda nada: de noche, con pocos teléfonos abiertos, el relevo es más débil (menos
    redes para contradecir y más "sin datos").
  - Una hora inventada entre dos horas reales no la contradice la hora real siguiente (trae la estación a
    una hora más nueva), pero nunca deja a la estación más baja que una lectura más nueva; a lo más cambia el
    valor que se muestra.
  - Un teléfono de quien inventa en la misma /24 (o la misma /48, o detrás de la misma IP) que teléfonos
    honestos puede ganarles la hora nueva o el valor de una hora de su red: esa red no manda bien esa hora (las
    demás sí). Desde ahí también puede callar a esa red: de cada red cuentan solo sus ORIGENES_POR_RED
    orígenes más recientes (SQL_FORMAS), así que con 8 orígenes que mandan más tarde tapa a los honestos de
    esa red; y los límites de envíos de la RPC (6 por hora por origen y 60 por red) rechazan antes de guardar
    el envío, así que gastando esos 60 envíos por hora deja a esa red fuera de mandaron. Una red callada ni
    confirma ni contradice.
  - Con el buzón lleno no se confirma nada nuevo: una crecida real que llega por los teléfonos espera a que la
    purga lo baje del techo (la falla 'buzon_lleno' lo dice). Pocas redes pueden llenarlo para todos (no hay
    una cuota por red).

actualizar(), en una sola transacción:
  1. Si faltan las tablas de la migración, solo su latido, con la falla 'migracion'.
  2. Sin el candado de la ingesta, lo que ella no escribe: privado.ana_estacion al día con las lecturas de ANA
     directo (origen null) de ayer u hoy que ya están en lectura_caudal (SQL_ESTACIONES; lo que la ingesta
     escriba mientras tanto entra en la próxima vuelta), el buzón (SQL_ENVIOS), las formas de cada lectura
     agrupadas en la base (SQL_FORMAS, con contra y su edad, con un tope de LIMITE_FORMAS_S segundos: si no
     alcanza, la falla 'buzon_lento' y no se decide nada), el consenso, los rechazos, los umbrales y la
     cuenta del buzón (SQL_CUENTA: lleno, la pasada cuenta como no respondida).
  3. El candado de la ingesta (guardar.SQL_CANDADO) y, ya con él, los latidos que deciden el salto (la
     ingesta y el relevo 'ana' escriben el suyo con este mismo candado: si escribieron mientras se armaban
     las formas, se ven aquí): en serie con ellos, el salto y lo que se escribe. Lo que quedó en disputa se
     deshace (SQL_DESHACER), aunque la tarea se salte.
  4. Se salta (no arma la pasada; sí deshace, purga y escribe su latido) si la ingesta leyó ANA directo
     hace relevo_ana.RELEVO_FRESCO_MIN minutos o menos (su latido trae caudal, con fallas o sin ellas) o si
     el relevo 'ana' está fresco (relevo_ana.fresco, con un latido 'ana' que no es de esta tarea).
  5. Si no, la pasada, decidir, las estaciones con otros umbrales sin dato y guardar.escribir_ana
     (comunidad=True). El latido 'ana' solo si la pasada respondió, con al_dia_en: desde ahí se mide si está
     al día (titular, web y snapshot).
  6. La purga del buzón: votos, vistos y envíos de antes de ayer o de hace más de PURGA_DIAS días, los votos
     de horas anteriores a una lectura madura vistos antes de su margen salvo el más nuevo de cada origen
     (ya no pueden contradecir nada; una lectura que no madura no purga nada), las sales de antes de ayer y
     las marcas de rechazo y de umbral de hace más de PURGA_DIAS días. Después, la cuenta otra vez (para el
     detalle).
  7. Su latido 'ana_comunidad', siempre.
Sin SUPABASE_DB_URL falla como las demás tareas (db.conectar). Que no haya bastantes teléfonos no es una
excepción: lo dicen los latidos y queda un aviso en el log.

Resumen del latido 'ana' (solo cuando la pasada respondió): el del relevo 'ana' (caudal, alertas, fechas,
fallas y avisos; ver relevo_ana.py) más
  fuente       'comunidad' (FUENTE)
  al_dia_en    ISO de cuándo mandaron un reporte (de ayer o de hoy) CONSENSO_MIN redes: de la fecha más al
               día, el último envío de la CONSENSO_MIN-ésima red más reciente, con filas que calzaron o, de
               hoy, vacío de una red que también mandó el de ayer
Resumen del latido 'ana_comunidad' (siempre; es público: lo que leen el titular y la web y, para quien opera,
salto, caudal y alertas, que no dicen nada que no se vea en lectura_caudal y alerta, también públicas):
  salto        None si armó la pasada; 'ingesta' (la ingesta lee ANA directo) o 'relevo' (el relevo 'ana'
               está fresco)
  sin_telefonos  True si hoy no bastan las redes que mandaron el reporte (como arriba) y no es por algo
               nuestro: el buzón lleno o lento, el límite de todos, rechazos recientes de formato, tamaño o
               filas, otros umbrales que mandan RESPALDO_MIN redes o envíos de CONSENSO_MIN redes sin ninguna
               fila que calce; ni porque ANA no traiga nada de hoy (hoy_vacio). Solo entonces el titular y la
               web dicen que ningún teléfono confirma los caudales (faltan_telefonos)
  hoy_vacio    True si el reporte de hoy más reciente que mandaron los teléfonos vino vacío ("[]") y ninguno
               con filas después: ANA todavía no trae nada de hoy, y que el relevo no esté al día no es una
               falla de nadie (hoy_vacio(): el titular y la web no culpan a SIFEC ni a los teléfonos)
  umbrales     las estaciones ("Estación (Río)") a las que RESPALDO_MIN redes les mandan otros umbrales en la
               ventana de hoy: quedan sin dato hasta revisarlas (umbrales_por_revisar(); el titular y la web
               lo dicen). Vacía si la tarea se salta
  al_dia_en    como en el latido 'ana'
  caudal, alertas   lo que escribió escribir_ana (None: no escribió)
  fallas       las de la pasada ('ana:<fecha>', 'ana:<fecha>:vacio' o 'ana:<fecha>:sin_consenso'),
               'buzon_lleno' (el buzón llegó a TECHO_BYTES o TECHO_ENVIOS o la RPC rechazó por eso hace
               poco: la pasada cuenta como no respondida), 'buzon_lento' (las formas no se alcanzaron a
               armar en LIMITE_FORMAS_S), 'limite_global' (la RPC rechazó votos por el límite de todos hace
               poco), 'umbrales' (ver arriba), 'rechazos' (hoy no basta y es por rechazos o envíos que no
               calzan, ver sin_telefonos) o 'migracion'
  avisos       los de la pasada, cuántas estaciones están en disputa o ya tenían una lectura más nueva y
               las estaciones con otros umbrales que mandan RESPALDO_MIN redes (hay que revisarlas)
SQL_LATIDO les agrega ok_en, fallando_desde y escritor. Lo demás (envíos y redes por fecha, votos, envíos
guardados, confirmadas, rechazos, deshechas, subidas, esperan, purgados, estaciones) va al log y en
"detalle" de lo que devuelve actualizar (el resultado de Celery), nunca al latido.

Corrida suelta, dentro del contenedor worker:
    docker compose run --rm worker python -m backend.ingesta.relevo_comunidad
"""
from __future__ import annotations

import json
import logging
from dataclasses import dataclass, field
from datetime import date, datetime, time, timedelta
from typing import Callable, NamedTuple

from backend import alerts
from backend.connectors import ana
from backend.connectors.senamhi import HORA_PERU
from backend.db import conectar
from backend.ingesta import guardar, recolectar, relevo_ana
from backend.ingesta.departamentos import nombre_departamento
from backend.ingesta.guardar import SQL_LATIDO
from backend.ingesta.recolectar import Pasada

log = logging.getLogger(__name__)

SERVICIO = "ana_comunidad"
# resumen.fuente del latido 'ana' cuando lo escribe esta tarea (el titular, la web y el snapshot la reconocen).
FUENTE = "comunidad"
# Redes distintas que bastan para usar una lectura y para que el reporte de una fecha cuente como respondido: una.
CONSENSO_MIN = 1
# Redes distintas que hacen falta para lo que una sola no decide (ver el docstring): contradecir lo que mandó
# otra, ganarle en la misma hora, bajar en el acto la alerta que levantó un solo teléfono, dejar una estación sin
# dato por otros umbrales y que salga la notificación de una subida.
RESPALDO_MIN = 2
# El reporte de hoy cuenta con los envíos de las últimas 2 h: ANA publica cada hora y los teléfonos lo
# mandan cuando lo leen (al abrir la app o en segundo plano), no a una hora fija. El latido 'ana' lleva
# al_dia_en, y desde ahí (no desde la corrida) se mide si está al día. Es también la ventana de las redes que
# venían mandando el reporte cuando se confirmó una lectura (_al_tanto).
VENTANA_HOY_MIN = 120
# Lo que se manda después de este margen desde que llegó una lectura puede contradecirla: ANA publica
# con atraso y un teléfono puede haber leído el reporte justo antes; más de una hora después, no.
MARGEN_OMISION_MIN = 60
# La purga: votos, envíos y marcas de antes de ayer o de hace más de estos días.
PURGA_DIAS = 2
# Lecturas en disputa (y estaciones con otros umbrales) que se nombran en el log y en los avisos.
MAX_DISPUTADAS = 10
# Los techos del buzón de la RPC (privado.relevo_ana_cuenta): 32 MiB de votos y vistos y 200 000 envíos;
# lleno, la RPC rechaza lo nuevo hasta que esta tarea purgue.
TECHO_BYTES = 32 * 1024 * 1024
TECHO_ENVIOS = 200_000
# Cada cuánto corre esta tarea (backend/tareas.py) y hasta cuándo su latido 'ana_comunidad' dice cómo
# están los teléfonos ahora (faltan_telefonos, hoy_vacio, umbrales_por_revisar): 3 vueltas.
CADENCIA_MIN = 10
LATIDO_VIVO_MIN = 3 * CADENCIA_MIN
# Cada cuánto vuelve a mandar la app el reporte de hoy. El contrato con la app (el mismo texto en el docstring,
# en la cabecera de la migración y en el comment on function de relevo_ana):
#   1. La app lee el reporte de ANA de hoy y lo manda mientras está abierta y en pantalla: al abrir y después
#      cada hora (no antes de 50 min desde su último envío de esa fecha), aunque no haya cambiado y aunque el
#      servidor ya tenga datos al día por los teléfonos. Solo deja de leer para el relevo si ANA directo (el
#      latido 'ana') está al día: un latido 'ana' sin fuente 'comunidad' y sin fallas, o uno 'ingesta', con
#      caudal y de los últimos 90 min (lo que hace saltar a la tarea ana_comunidad).
#   2. Antes del de hoy manda el de ayer si el de hoy viene vacío ("[]") o si no mandó el de ayer en las
#      últimas 6 h.
#   3. Como mucho 6 envíos por hora por teléfono, con p_version = la versión de la app. Un rechazo no se
#      reintenta en esa hora.
#   4. Con la app cerrada no manda nada (un relevo en segundo plano es una decisión abierta).
REENVIO_MIN = 60
# Cuándo madura una lectura (ver el docstring: hasta entonces no baja una alerta): el margen, un reenvío de la
# app, para que cada red honesta que sigue mandando alcance a contradecirla, y una vuelta. Igual con muchas redes:
# quien inventa puede tener cuatro.
MADURA_MIN = MARGEN_OMISION_MIN + REENVIO_MIN + CADENCIA_MIN
# Una subida en el acto puede venir de las lecturas de las últimas 3 h de la estación (titular.FRESCO_H):
# una alerta de hace un día no vuelve a subir una estación que ya bajó.
VENTANA_SUBIDA_H = 3
# De cada fecha y red, SQL_FORMAS mira solo los envíos de sus 8 orígenes más recientes: una red honesta tiene
# pocos teléfonos, y con cientos de orígenes de una red (una IPv6 que cambia de /64, o quien los junta) las
# formas tardaban más que su tope (LIMITE_FORMAS_S). Quien tiene 8 orígenes en una red tapa a los honestos de
# esa red (el docstring, en "Lo que queda").
ORIGENES_POR_RED = 8
# Lo que puede tardar SQL_FORMAS (statement_timeout, en segundos): la tarea tiene 180 s antes de que Celery
# la corte (backend/tareas.py) y no debe tener tomado nada mientras tanto.
LIMITE_FORMAS_S = 60
# El código de Postgres de una sentencia cortada por statement_timeout (query_canceled).
SQLSTATE_CORTADA = "57014"
# Rechazos de la RPC que son por un límite nuestro o por algo que SIFEC no entiende, no porque falten
# teléfonos.
LIMITES_PROPIOS = ("lleno", "limite_global")
RECHAZOS_PROPIOS = ("formato", "tamano", "fila")
AVISO_SIN_TABLAS = ("relevo comunitario: faltan las tablas (migración 20261222220000_relevo_ana_comunidad "
                    "pendiente); no se leyó nada")

# Si la migración ya se aplicó (to_regclass da null si falta la tabla o el esquema).
SQL_HAY_TABLAS = ("select to_regclass('privado.relevo_ana_voto') is not null "
                  "and to_regclass('privado.relevo_ana_envio') is not null "
                  "and to_regclass('privado.relevo_ana_vista') is not null "
                  "and to_regclass('privado.ana_estacion') is not null "
                  "and to_regclass('privado.relevo_ana_rechazo') is not null "
                  "and to_regclass('privado.relevo_ana_umbral') is not null "
                  "and to_regclass('privado.relevo_ana_cuenta') is not null "
                  "and to_regclass('privado.relevo_sal') is not null")
# privado.ana_estacion al día con la lectura de ANA directo (origen null: la ingesta o el relevo 'ana') más
# nueva de ayer u hoy de cada estación conocida (el orden de la siembra de la migración: manda la más nueva).
# Las del relevo comunitario no cuentan: los votos nunca cambian una estación. Solo cambia las filas en que
# algo es distinto y no agrega estaciones. Parámetro: ayer (Perú).
SQL_ESTACIONES = (
    "update privado.ana_estacion e set lat = n.lat, lon = n.lon, umbral_alerta = n.umbral_alerta, "
    "umbral_emergencia = n.umbral_emergencia, departamento = n.departamento, provincia = n.provincia, "
    "unidad = n.unidad, actualizada = now() "
    "from (select distinct on (c.estacion, coalesce(c.rio, '')) c.estacion, coalesce(c.rio, '') as rio, "
    "c.lat, c.lon, c.umbral_alerta, c.umbral_emergencia, c.departamento, c.provincia, c.unidad "
    "from public.lectura_caudal c "
    "where c.fecha >= %s and c.estacion <> '' and c.lat is not null and c.lon is not null "
    "and c.origen is null "
    "order by c.estacion, coalesce(c.rio, ''), c.fecha desc, c.hora desc, c.id desc) n "
    "where e.estacion = n.estacion and e.rio = n.rio "
    "and (e.lat, e.lon, e.umbral_alerta, e.umbral_emergencia, e.departamento, e.provincia, e.unidad) "
    "is distinct from (n.lat, n.lon, n.umbral_alerta, n.umbral_emergencia, n.departamento, n.provincia, n.unidad)"
)
# Los latidos que deciden el salto, con la hora de la BD (la misma que escribió latido.ts).
SQL_LATIDOS = "select servicio, ts, resumen, now() from latido where servicio in ('ingesta', 'ana')"
# El buzón por fecha y red, con la hora de la BD: envíos, el último con filas que calzaron, el último "[]" de
# una red que en los VENTANA_HOY_MIN minutos anteriores mandó el de ayer con filas que calzaron (con_ayer: lo
# anota la RPC, con la sal de ayer, sin guardar la red de ayer) y el último con filas sin ninguna que calce
# (null si no hay). Sin la red: solo se cuentan. Parámetros: ayer y hoy.
SQL_ENVIOS = (
    "select fecha, count(*), max(recibido) filter (where filas > descartadas), "
    "max(recibido) filter (where filas = 0 and con_ayer), "
    "max(recibido) filter (where filas > 0 and filas = descartadas), now() "
    "from privado.relevo_ana_envio where fecha between %s and %s group by fecha, red"
)
# Las formas de cada lectura de ayer y hoy, agrupadas en la base por estación y sin una consulta por cada
# forma (con muchos votos, una consulta por forma tardaba minutos con el candado de la ingesta tomado):
# cuántas redes la mandaron así, cuándo la mandó así la CONSENSO_MIN-ésima red (confirmada_en: el primer voto
# de cada red, en orden) y hace cuánto (edad, con la hora de la BD); cuántas redes la contradicen pasado el
# margen (contra) y sin esperarlo (contra_ya): las que tienen un origen que mandó el reporte de esa fecha
# después de confirmarse (con filas que calzaron, o "[]") sin haber visto la estación a esa hora o después
# (lo más nuevo que vio cada origen de la estación: la hora más nueva y la última vez, de sus votos y de lo
# visto); cuántas redes que mandaron el reporte de esa fecha desde VENTANA_HOY_MIN minutos antes de
# confirmarse no la votaron así (pendientes), y la estación conocida. De cada fecha y red cuentan los envíos de
# sus ORIGENES_POR_RED orígenes más recientes (mandaron). Parámetros: ayer y hoy (envíos), ORIGENES_POR_RED,
# ayer y hoy (votos), CONSENSO_MIN, MARGEN_OMISION_MIN tres veces y VENTANA_HOY_MIN.
SQL_FORMAS = (
    "with mandaron as materialized (select fecha, red, origen, ultimo from (select fecha, red, origen, ultimo, "
    "row_number() over (partition by fecha, red order by ultimo desc, origen) as n "
    "from (select fecha, red, origen, max(recibido) as ultimo from privado.relevo_ana_envio "
    "where fecha between %s and %s and (filas = 0 or filas > descartadas) group by fecha, red, origen) m) o "
    "where n <= %s), "
    "votos as materialized (select dense_rank() over (order by fecha, estacion, rio) as est, fecha, estacion, rio, "
    "hora, valor, tendencia, red, origen, recibido, visto from privado.relevo_ana_voto "
    "where fecha between %s and %s), "
    "estaciones as materialized (select distinct est, fecha, estacion, rio from votos), "
    "vio as materialized (select est, red, origen, max(hora) as hora, max(visto) as visto "
    "from (select est, red, origen, hora, visto from votos union all "
    "select e.est, s.red, s.origen, s.hora, s.visto from privado.relevo_ana_vista s "
    "join estaciones e on e.fecha = s.fecha and e.estacion = s.estacion and e.rio = s.rio) x "
    "group by est, red, origen), "
    "vistas as materialized (select e.est, m.red, m.origen, m.ultimo, s.hora, s.visto from estaciones e "
    "join mandaron m on m.fecha = e.fecha "
    "left join vio s on s.est = e.est and s.red = m.red and s.origen = m.origen), "
    "por_forma as materialized (select dense_rank() over (order by est, hora, valor, tendencia) as id, est, hora, "
    "valor, tendencia, red, primero from (select est, hora, valor, tendencia, red, min(recibido) as primero "
    "from votos group by est, hora, valor, tendencia, red) v), "
    "formas as materialized (select id, est, hora, valor, tendencia, count(*) as redes, "
    "(array_agg(primero order by primero))[%s] as confirmada_en from por_forma "
    "group by id, est, hora, valor, tendencia), "
    "en_contra as (select f.id, v.red, greatest(v.ultimo, v.visto) > f.confirmada_en + make_interval(mins => %s) "
    "and not coalesce(v.hora >= f.hora and v.visto > f.confirmada_en + make_interval(mins => %s), false) "
    "as despues, not coalesce(v.hora >= f.hora and v.visto > f.confirmada_en, false) as ya "
    "from formas f join vistas v on v.est = f.est and v.ultimo > f.confirmada_en "
    "where not coalesce(v.hora >= f.hora and v.visto > f.confirmada_en, false) "
    "or not coalesce(v.hora >= f.hora and v.visto > f.confirmada_en + make_interval(mins => %s), false)), "
    "contra as (select id, count(distinct red) filter (where despues) as contra, "
    "count(distinct red) filter (where ya) as ya from en_contra group by id), "
    "pendientes as (select f.id, count(*) as pendientes from formas f "
    "join (select est, red, max(ultimo) as ultimo from vistas group by est, red) r "
    "on r.est = f.est and r.ultimo >= f.confirmada_en - make_interval(mins => %s) "
    "where not exists (select 1 from por_forma p where p.id = f.id and p.red = r.red) group by f.id) "
    "select e.fecha, e.estacion, e.rio, f.hora, f.valor, f.tendencia, f.redes, f.confirmada_en, "
    "now() - f.confirmada_en, coalesce(c.contra, 0), coalesce(c.ya, 0), coalesce(p.pendientes, 0), "
    "a.estacion is not null, a.lat, a.lon, a.umbral_alerta, a.umbral_emergencia, a.departamento, "
    "a.provincia, a.unidad "
    "from formas f join estaciones e on e.est = f.est left join contra c on c.id = f.id "
    "left join pendientes p on p.id = f.id "
    "left join privado.ana_estacion a on a.estacion = e.estacion and a.rio = e.rio"
)
# El tope de SQL_FORMAS solo para esa sentencia, dentro de un savepoint: anota el de antes y pone el nuevo
# (local a la transacción); SQL_RESTAURAR vuelve al de antes. Si SQL_FORMAS se corta, volver al savepoint
# deshace también el tope. Parámetros: el tope ('60s') y el de antes.
SAVEPOINT_FORMAS = "savepoint formas"
SQL_LIMITE = ("with antes as materialized (select current_setting('statement_timeout') as t) "
              "select t, set_config('statement_timeout', %s, true) from antes")
SQL_RESTAURAR = "select set_config('statement_timeout', %s, true)"
VOLVER_FORMAS = "rollback to savepoint formas"
SOLTAR_FORMAS = "release savepoint formas"
# Deshace lecturas en disputa que escribió esta tarea: sin valor y en 's.d.' (una de ANA directo no se toca).
# Parámetros: listas de estación, río, fecha y hora.
SQL_DESHACER = (
    "update public.lectura_caudal c set valor = null, estado = 's.d.' "
    "from unnest(%s::text[], %s::text[], %s::date[], %s::text[]) as d (estacion, rio, fecha, hora) "
    "where c.origen = 'comunidad' and c.estacion = d.estacion and c.rio = d.rio and c.fecha = d.fecha "
    "and c.hora = d.hora and c.valor is not null"
)
# Deja sin dato la estación con otros umbrales: su lectura más nueva desde ayer, si es de esta tarea y tiene
# valor (una de ANA directo no se toca, ni una más vieja: la estación ya se ve sin dato). Parámetros: listas
# de estación y río, y ayer dos veces.
SQL_SIN_DATO = (
    "update public.lectura_caudal c set valor = null, estado = 's.d.' "
    "from unnest(%s::text[], %s::text[]) as d (estacion, rio) "
    "where c.origen = 'comunidad' and c.estacion = d.estacion and coalesce(c.rio, '') = d.rio "
    "and c.fecha >= %s and c.valor is not null "
    "and not exists (select 1 from public.lectura_caudal n where n.estacion = c.estacion "
    "and coalesce(n.rio, '') = d.rio and n.fecha >= %s and (n.fecha, n.hora) > (c.fecha, c.hora))"
)
# Por fecha, cuántas estaciones mandaron con valor CONSENSO_MIN redes o más (para sin_consenso). Parámetros:
# ayer, hoy y CONSENSO_MIN.
SQL_MANDADAS = (
    "select fecha, count(*) from (select fecha, estacion, rio from privado.relevo_ana_voto "
    "where fecha between %s and %s and valor is not null group by fecha, estacion, rio "
    "having count(distinct red) >= %s) m group by fecha"
)
# La lectura con valor más nueva de cada estación desde ayer, de ANA directo o de este relevo (después de
# SQL_DESHACER: una deshecha ya no cuenta), con su origen ('comunidad': de este relevo). Parámetro: ayer.
SQL_GUARDADAS = (
    "select distinct on (estacion, coalesce(rio, '')) estacion, coalesce(rio, ''), fecha, hora, origen "
    "from public.lectura_caudal where fecha >= %s and valor is not null "
    "order by estacion, coalesce(rio, ''), fecha desc, hora desc"
)
# Las alertas de ríos de ahora: el nivel de cada estación y, por su detalle, si la levantó un solo teléfono
# (guardar.DETALLE_UN_TELEFONO).
SQL_NIVELES = "select referencia, nivel, detalle from public.alerta where tipo in ('caudal', 'nivel_bajo')"
# Las marcas de rechazo de la RPC de las últimas 24 h por motivo: minutos con rechazos, y los de la ventana
# de hoy aparte. Parámetro: VENTANA_HOY_MIN.
SQL_RECHAZOS = (
    "select motivo, count(*), count(*) filter (where minuto > now() - make_interval(mins => %s)) "
    "from privado.relevo_ana_rechazo where minuto > now() - interval '1 day' group by motivo"
)
# Las estaciones con otros umbrales de las últimas 24 h, por fecha (la red cambia con su sal): cuántas redes
# los mandaron, y cuántas en las horas de la ventana de hoy. Parámetro: VENTANA_HOY_MIN.
SQL_UMBRALES = (
    "select estacion, rio, fecha, count(distinct red), "
    "count(distinct red) filter (where hora >= date_trunc('hour', now() - make_interval(mins => %s))) "
    "from privado.relevo_ana_umbral where hora > now() - interval '1 day' group by estacion, rio, fecha"
)
# Votos que ya no hacen falta: de horas anteriores a una lectura madura de cada estación y fecha, salvo los
# vistos después de su margen (todavía pueden contradecir algo) y el más nuevo de cada origen (lo que ese
# origen vio de la estación: si la madura queda después en disputa, la lectura de antes sigue respaldada).
# Parámetros: listas de estación, río, fecha, hora y confirmada_en, y MARGEN_OMISION_MIN.
SQL_PURGA_INUTILES = (
    "delete from privado.relevo_ana_voto v "
    "using unnest(%s::text[], %s::text[], %s::date[], %s::text[], %s::timestamptz[]) "
    "as c (estacion, rio, fecha, hora, desde) "
    "where v.fecha = c.fecha and v.estacion = c.estacion and v.rio = c.rio and v.hora < c.hora "
    "and v.visto <= c.desde + make_interval(mins => %s) "
    "and exists (select 1 from privado.relevo_ana_voto n where n.fecha = v.fecha and n.estacion = v.estacion "
    "and n.rio = v.rio and n.red = v.red and n.origen = v.origen and n.hora > v.hora)"
)
# La purga. Parámetros: ayer (Perú) y PURGA_DIAS; las sales, solo ayer. Los triggers de la migración bajan
# la cuenta de votos, vistos y envíos.
SQL_PURGA_VOTOS = ("delete from privado.relevo_ana_voto "
                   "where fecha < %s or recibido < now() - make_interval(days => %s)")
SQL_PURGA_VISTAS = ("delete from privado.relevo_ana_vista "
                    "where fecha < %s or visto < now() - make_interval(days => %s)")
SQL_PURGA_ENVIOS = ("delete from privado.relevo_ana_envio "
                    "where fecha < %s or recibido < now() - make_interval(days => %s)")
SQL_PURGA_SALES = "delete from privado.relevo_sal where fecha < %s"
SQL_PURGA_RECHAZOS = "delete from privado.relevo_ana_rechazo where minuto < now() - make_interval(days => %s)"
SQL_PURGA_UMBRALES = "delete from privado.relevo_ana_umbral where hora < now() - make_interval(days => %s)"
# Cuántos votos, bytes de votos y vistos, y envíos quedan (los llevan los triggers de la migración).
SQL_CUENTA = "select votos, bytes, envios from privado.relevo_ana_cuenta where id = 1"

# El nivel de una alerta de río (las de evaluar_caudal: alerta o emergencia).
_RANGO = {"alerta": 1, "emergencia": 2}


class SinConfirmar(Exception):
    """El reporte de una fecha no lo mandaron bastantes redes: cuenta como un pedido a ANA que falló."""


class SinConsenso(Exception):
    """Los teléfonos mandaron el reporte de una fecha pero no se confirmó: 'ana:<fecha>:sin_consenso'."""
    sufijo = "sin_consenso"


class _Forma(NamedTuple):
    """Una fila de SQL_FORMAS: una lectura, una forma de mandarla, sus redes y la estación conocida."""
    fecha: date
    estacion: str
    rio: str
    hora: str                          # 'HH:MM', hora de Perú
    valor: float | None
    tendencia: str | None              # Ascendente, Descendente, Estable o None
    redes: int
    confirmada_en: datetime | None     # cuándo la mandó así la CONSENSO_MIN-ésima red (la primera)
    edad: timedelta | None             # hace cuánto (None sin confirmar)
    contra: int                        # redes que la contradicen pasado el margen
    contra_ya: int                     # redes que la contradicen sin esperar el margen
    pendientes: int                    # redes que venían mandando el reporte y todavía no la vieron
    conocida: bool                     # está en privado.ana_estacion; lo que sigue es de ella
    lat: float | None
    lon: float | None
    umbral_alerta: float | None
    umbral_emergencia: float | None
    departamento: str | None
    provincia: str | None
    unidad: str | None


class _Lectura(NamedTuple):
    """Una lectura decidida (con alguna forma fuerte) de una estación."""
    fecha: date
    hora: str
    fuertes: tuple[_Forma, ...]        # las formas que cuentan (confirmar), la elegida primero
    motivo: str | None                 # None: confirmada; 'valor' u 'omision': en disputa


@dataclass
class Consenso:
    """Lo que deciden los votos (confirmar)."""
    reportes: dict[date, list[dict]] = field(default_factory=dict)   # por fecha, filas como las de ANA
    # las que están en disputa y las de una sola red que dos contradicen: {estacion, rio, fecha, hora, motivo},
    # nuevas primero
    disputadas: list[dict] = field(default_factory=list)
    excluidas: set[tuple[str, str]] = field(default_factory=set)     # (estación, río) con la más nueva en disputa
    estaciones: dict[tuple[str, str], list[_Lectura]] = field(default_factory=dict)   # en orden de fecha y hora
    ignorados: int = 0                                               # redes de formas de estaciones desconocidas


@dataclass
class Decision:
    """Lo que la pasada hace con cada estación (decidir)."""
    caudales: list[tuple[date, ana.EstacionCaudal]] = field(default_factory=list)   # las lecturas que se escriben
    caudal_ok: list[str] = field(default_factory=list)    # re-evaluadas: sus alertas se reemplazan por `alertas`
    alertas: list[dict] = field(default_factory=list)
    conservar: list[str] = field(default_factory=list)    # esperan: sus alertas no se tocan, ni por viejas
    subidas: int = 0
    esperan: int = 0
    atrasadas: int = 0                                     # ya tenían una lectura más nueva que las decididas


class Buzon(NamedTuple):
    """Lo que dicen los envíos (_buzon), por fecha."""
    envios: dict[date, int]            # envíos aceptados que siguen en el buzón
    redes: dict[date, int]             # redes que cuentan para que el reporte cuente como respondido
    al_dia_en: datetime | None
    sin_calzar: dict[date, int]        # redes que en la ventana de hoy mandaron filas y ninguna calzó
    hoy_vacio: bool = False            # el reporte de hoy más reciente vino vacío y ninguno con filas después


def _fila(g: _Forma) -> dict:
    """Una lectura confirmada como fila del reporte de ANA (lo que lee ana.estaciones_de), sin claves vacías:
    str(None) daría 'None'. Todo menos el valor, la tendencia y la hora es de la estación conocida."""
    fila = {"ESTACION": g.estacion, "RIO": g.rio, "DEPARTAMENTO": g.departamento, "PROVINCIA": g.provincia,
            "VALOR": g.valor, "UNIDADMEDIDA": g.unidad, "UALERTA": g.umbral_alerta,
            "UEMERGENCIA": g.umbral_emergencia, "TENDENCIA": g.tendencia, "HORA": g.hora,
            "LATITUD": g.lat, "LONGITUD": g.lon}
    return {k: v for k, v in fila.items() if v is not None}


def _estacion(g: _Forma) -> ana.EstacionCaudal:
    """Una forma como la EstacionCaudal que escribe la ingesta (el mismo estado y el departamento con su
    nombre, como recolectar._caudal)."""
    [c] = ana.estaciones_de([_fila(g)])
    c.departamento = nombre_departamento(c.departamento) or ""
    return c


def _momento(fecha: date, hora: str) -> datetime:
    """La fecha y hora de una lectura (hora de Perú, sin zona)."""
    hh, mm = hora.split(":")
    return datetime.combine(fecha, time(int(hh), int(mm)))


def _medianoche(fecha: date) -> datetime:
    """El fin de esa fecha en el Perú (la medianoche siguiente, con zona)."""
    return datetime.combine(fecha + timedelta(days=1), time(0), tzinfo=HORA_PERU)


def _madura(g: _Forma, hoy: date) -> bool:
    """Una forma fuerte lleva confirmada MADURA_MIN minutos con menos redes en contra que las que la mandaron, a lo
    más una; la de una fecha anterior a `hoy`, solo si maduró antes de la medianoche de su fecha (ver el
    docstring)."""
    if g.edad is None or g.contra >= min(g.redes, RESPALDO_MIN) or g.edad < timedelta(minutes=MADURA_MIN):
        return False
    return g.fecha >= hoy or g.confirmada_en + timedelta(minutes=MADURA_MIN) <= _medianoche(g.fecha)


def _en_pie(g: _Forma) -> bool:
    """Menos de RESPALDO_MIN redes contradicen esa forma, ya o pasado el margen: una red sola no frena a otra."""
    return g.contra < RESPALDO_MIN and g.contra_ya < RESPALDO_MIN


def _al_tanto(g: _Forma, hoy: date) -> bool:
    """Una forma de hoy que mandaron RESPALDO_MIN redes, en pie, que ya vieron las redes que venían mandando el
    reporte salvo a lo más una (ver el docstring)."""
    return g.fecha == hoy and g.redes >= RESPALDO_MIN and _en_pie(g) and g.pendientes < RESPALDO_MIN


def _mas_nueva(lecturas: list[_Lectura], cumple: Callable[[_Lectura], bool]) -> int | None:
    """El índice de la más nueva de esas lecturas (en orden) que cumple, con valor o, si ninguna que cumple
    trae valor, la más nueva que cumple. None si no hay."""
    sirven = [i for i, l in enumerate(lecturas) if cumple(l)]
    con_valor = [i for i in sirven if lecturas[i].fuertes[0].valor is not None]
    return (con_valor or sirven or [None])[-1]


def _rango(g: _Forma) -> int:
    """El nivel en que deja una forma a su estación (0 normal, nivel bajo normal o sin dato; 1 alerta; 2
    emergencia)."""
    return _RANGO.get(_estacion(g).estado, 0)


def _respaldada(g: _Forma, lecturas: list[_Lectura], hoy: date) -> bool:
    """El nivel que da esa forma no lo dice un solo teléfono: la mandaron RESPALDO_MIN redes, o alguna lectura sin
    disputa de las VENTANA_SUBIDA_H horas anteriores (o ella misma), igual de alta, la mandaron RESPALDO_MIN redes
    o ya maduró."""
    if g.redes >= RESPALDO_MIN:
        return True
    hasta = _momento(g.fecha, g.hora)
    desde = hasta - timedelta(hours=VENTANA_SUBIDA_H)
    return any((f.redes >= RESPALDO_MIN or _madura(f, hoy)) and _rango(f) >= _rango(g)
               for l in lecturas if l.motivo is None and desde <= _momento(l.fecha, l.hora) <= hasta
               for f in l.fuertes)


def confirmar(filas) -> Consenso:
    """
    Lo que cuenta de las formas (las filas de SQL_FORMAS), con la regla del docstring del módulo: las lecturas
    de cada estación, las que están en disputa (y las de una sola red que dos contradicen: no cuentan, pero se
    deshacen si ya se escribieron), las estaciones con la más nueva en disputa y los reportes de cada fecha para
    ver si la pasada respondió.
    """
    c = Consenso()
    lecturas: dict[tuple, list[_Forma]] = {}
    for fila in filas:
        g = _Forma(*fila)
        if not g.conocida:
            c.ignorados += g.redes
            continue
        lecturas.setdefault((g.estacion, g.rio, g.fecha, g.hora), []).append(g)
    for (estacion, rio, fecha, hora), formas in sorted(lecturas.items(), key=lambda x: x[0]):
        mandadas = [g for g in formas if g.redes >= CONSENSO_MIN]
        if not mandadas:
            continue   # todavía no se decide
        fuertes = [g for g in mandadas if g.redes >= RESPALDO_MIN]
        if fuertes:
            motivo = "valor" if len(fuertes) > 1 else "omision" if fuertes[0].contra >= RESPALDO_MIN else None
        else:
            # de una sola red: las que dos no contradicen, la que deja más alta a la estación primero y, entre
            # iguales, la que llegó al último
            fuertes = sorted((g for g in mandadas if g.contra < RESPALDO_MIN),
                             key=lambda g: (_rango(g), g.confirmada_en), reverse=True)
            motivo = None if fuertes else "omision"
        if motivo:
            c.disputadas.append({"estacion": estacion, "rio": rio, "fecha": fecha.isoformat(), "hora": hora,
                                 "motivo": motivo})
        if fuertes:
            c.estaciones.setdefault((estacion, rio), []).append(_Lectura(fecha, hora, tuple(fuertes), motivo))
    for clave, lista in c.estaciones.items():
        if lista[-1].motivo:
            c.excluidas.add(clave)   # la más nueva, en disputa: fuera de todas las fechas
            continue
        por_fecha = {l.fecha: l for l in lista}   # la más nueva de cada fecha (van en orden)
        for fecha in sorted(por_fecha):
            if por_fecha[fecha].motivo is None:
                c.reportes.setdefault(fecha, []).append(_fila(por_fecha[fecha].fuertes[0]))
    c.disputadas.sort(key=lambda d: (d["estacion"], d["rio"]))
    c.disputadas.sort(key=lambda d: (d["fecha"], d["hora"]), reverse=True)
    return c


def decidir(consenso: Consenso, guardadas: dict[tuple[str, str], tuple[date, str]],
            niveles: dict[str, int], solo_subidas: bool = False, hoy: date | None = None,
            bloqueadas=frozenset(), de_comunidad=frozenset(), de_uno=frozenset()) -> Decision:
    """
    Qué se hace con cada estación (la regla del docstring del módulo): `guardadas`, la fecha y hora de su
    lectura con valor más nueva en lectura_caudal (SQL_GUARDADAS); `niveles`, el nivel de su alerta de río de
    ahora (1 alerta, 2 emergencia; SQL_NIVELES). Con `solo_subidas` (la pasada no respondió) solo sube en el
    acto: ni escribe nada más ni re-evalúa, salvo la alerta de un solo teléfono que ya maduró en ese nivel. `hoy`: la fecha de Perú (por defecto, la de ahora). `bloqueadas`:
    las referencias de las estaciones con otros umbrales, que solo suben en el acto. `de_comunidad`: las
    (estación, río) cuya guardada escribió este relevo (las demás, ANA directo). `de_uno`: las referencias cuya
    alerta de ahora la levantó un solo teléfono. Cada alerta sale con por_confirmar: True si la dice un solo
    teléfono (_respaldada).
    """
    hoy = hoy or datetime.now(HORA_PERU).date()
    d = Decision()
    ventana = timedelta(hours=VENTANA_SUBIDA_H)

    def alertas(g: _Forma, c: ana.EstacionCaudal, lecturas: list[_Lectura]) -> list[dict]:
        por_confirmar = not _respaldada(g, lecturas, hoy)
        return [{**a, "por_confirmar": por_confirmar} for a in alerts.evaluar_caudal([c])]

    for (estacion, rio), lecturas in consenso.estaciones.items():
        ref = f"{estacion} ({rio})"   # alerts.referencia_caudal
        nivel = niveles.get(ref, 0)
        guardada = guardadas.get((estacion, rio))
        # sube en el acto: de la madura más nueva en adelante y desde la guardada, salvo que la guardada sea de
        # este relevo y no esté madura ni al día (puede ser de un solo teléfono: una lectura inventada a una hora
        # más nueva no tapa una crecida real); una lectura más vieja que la madura más nueva, o que una de ANA
        # directo, ya no dice cómo está el río
        piso = guardada
        if guardada is not None and (estacion, rio) in de_comunidad:
            suya = [l for l in lecturas if (l.fecha, l.hora) == tuple(guardada)]
            if suya and not any(_madura(g, hoy) or _al_tanto(g, hoy) for g in suya[0].fuertes):
                piso = None
        candidatas = [l for l in lecturas if piso is None or (l.fecha, l.hora) >= piso]
        i = _mas_nueva(candidatas, lambda l: l.motivo is None and _madura(l.fuertes[0], hoy))
        desde = _momento(candidatas[-1].fecha, candidatas[-1].hora) - ventana if candidatas else None
        mejor = None
        for lectura in candidatas[i or 0:]:
            if _momento(lectura.fecha, lectura.hora) < desde:
                continue
            for g in lectura.fuertes:
                if g.contra >= RESPALDO_MIN:
                    continue
                clave = (_rango(g), lectura.fecha, lectura.hora)
                if mejor is None or clave > mejor[0]:
                    mejor = (clave, lectura, g)
        if mejor is not None and mejor[0][0] > nivel:
            _, lectura, g = mejor
            c = _estacion(g)
            if lectura.motivo != "valor":
                d.caudales.append((lectura.fecha, c))
            d.caudal_ok.append(ref)
            d.alertas += alertas(g, c, lecturas)
            d.subidas += 1
            continue
        vigentes = [l for l in lecturas if guardada is None or (l.fecha, l.hora) >= guardada]
        if not vigentes:
            d.atrasadas += 1
            continue
        if ref not in bloqueadas and (not solo_subidas or ref in de_uno):
            def sirve(l: _Lectura) -> bool:
                g = l.fuertes[0]
                if l.motivo is not None:
                    return False
                if solo_subidas:
                    return _madura(g, hoy) and _rango(g) == nivel
                if _madura(g, hoy):
                    return True
                # sin madurar, lo que la deja en su nivel de ahora; y lo que la baja, si esa alerta la levantó un
                # solo teléfono y esto lo mandan dos redes
                return _en_pie(g) and (_rango(g) == nivel or (ref in de_uno and g.redes >= RESPALDO_MIN))
            j = _mas_nueva(vigentes, sirve)
            if j is not None:
                elegida = vigentes[j].fuertes[0]
                # el tope: lo más alto que dice una lectura más nueva, aunque no madure o esté en disputa
                tope = max((_rango(g) for l in vigentes[j + 1:] for g in l.fuertes), default=0)
                if tope <= _rango(elegida):
                    c = _estacion(elegida)
                    d.caudales.append((vigentes[j].fecha, c))
                    if c.valor is not None:   # como en la ingesta: sin valor no cuenta como re-evaluada
                        d.caudal_ok.append(ref)
                        d.alertas += alertas(elegida, c, lecturas)
                    continue
        d.conservar.append(ref)
        d.esperan += 1
    return d


def _maduras(consenso: Consenso, hoy: date) -> list[_Forma]:
    """De cada estación y fecha, la forma de su madura más nueva: lo único contra lo que se purgan votos de
    horas anteriores (lo que todavía no madura no purga nada)."""
    maduras: list[_Forma] = []
    for lecturas in consenso.estaciones.values():
        for fecha in sorted({l.fecha for l in lecturas}):
            del_dia = [l for l in lecturas if l.fecha == fecha]
            i = _mas_nueva(del_dia, lambda l: l.motivo is None and _madura(l.fuertes[0], hoy))
            if i is not None:
                maduras.append(del_dia[i].fuertes[0])
    return maduras


def _buzon(filas, ayer: date, hoy: date) -> Buzon:
    """
    De las filas de SQL_ENVIOS, por fecha: los envíos, las redes que cuentan para que el reporte cuente como
    respondido (las de hoy, solo con un envío con filas que calzaron en los últimos VENTANA_HOY_MIN minutos o
    un "[]" de hoy de esa ventana de una red que también mandó el de ayer), al_dia_en (de la fecha más al día,
    el último envío de la CONSENSO_MIN-ésima red más reciente, con filas que calzaron o, de hoy, ese "[]";
    None si no hay bastantes), las redes que en esa ventana mandaron filas sin que ninguna calzara y si el
    reporte de hoy más reciente vino vacío, sin ninguno con filas después (hoy_vacio).
    """
    ventana = timedelta(minutes=VENTANA_HOY_MIN)
    envios, redes, sin_calzar = {ayer: 0, hoy: 0}, {ayer: 0, hoy: 0}, {ayer: 0, hoy: 0}
    ultimos: dict[date, list[datetime]] = {ayer: [], hoy: []}
    vacio_hoy = con_filas_hoy = None
    for fecha, n, ultimo, vacio_con_ayer, sin_filas, ahora in filas:
        if fecha not in envios:
            continue
        envios[fecha] += n
        reciente = ultimo is not None and ahora - ultimo <= ventana
        if fecha != hoy:
            vacio_con_ayer = None   # el "[]" solo cuenta para hoy
        ultimo_red = max((t for t in (ultimo, vacio_con_ayer) if t is not None), default=None)
        if ultimo_red is not None:
            ultimos[fecha].append(ultimo_red)
        if fecha != hoy:
            redes[fecha] += ultimo is not None
        else:
            redes[hoy] += reciente or (vacio_con_ayer is not None and ahora - vacio_con_ayer <= ventana)
            vacio_hoy = max((t for t in (vacio_hoy, vacio_con_ayer) if t is not None), default=None)
            con_filas_hoy = max((t for t in (con_filas_hoy, ultimo) if t is not None), default=None)
        if sin_filas is not None and ahora - sin_filas <= ventana and not reciente:
            sin_calzar[fecha] += 1
    al_dia = [sorted(u, reverse=True)[CONSENSO_MIN - 1] for u in ultimos.values() if len(u) >= CONSENSO_MIN]
    hoy_vacio = vacio_hoy is not None and (con_filas_hoy is None or vacio_hoy > con_filas_hoy)
    return Buzon(envios, redes, max(al_dia) if al_dia else None, sin_calzar, hoy_vacio)


def _reporte(consenso: Consenso, redes: dict[date, int], mandadas: dict[date, int], hoy: date):
    """La fuente de recolectar._caudal: las estaciones confirmadas de cada fecha, SinConfirmar o SinConsenso
    (`mandadas`: las filas de SQL_MANDADAS por fecha)."""
    def reporte(fecha: date) -> list[ana.EstacionCaudal]:
        n = redes.get(fecha, 0)
        if n < CONSENSO_MIN:
            cuando = f" en los últimos {VENTANA_HOY_MIN} min" if fecha >= hoy else ""
            raise SinConfirmar(f"lo mandaron {n} redes{cuando} (mínimo: {CONSENSO_MIN})")
        estaciones = ana.estaciones_de(consenso.reportes.get(fecha, []))
        enviadas = mandadas.get(fecha, 0)
        confirmadas = sum(1 for e in estaciones if e.valor is not None)
        if enviadas >= recolectar.MIN_ESTACIONES_ANA > confirmadas:
            raise SinConsenso(f"los teléfonos mandaron {enviadas} estaciones con dato y se confirmaron "
                              f"{confirmadas} (un reporte completo trae {recolectar.MIN_ESTACIONES_ANA} o más)")
        return estaciones
    return reporte


def _salto(latidos) -> str | None:
    """
    Por qué no hace falta armar la pasada (las filas de SQL_LATIDOS): 'ingesta' si la ingesta leyó ANA
    directo hace RELEVO_FRESCO_MIN minutos o menos (su latido trae caudal; con fallas 'ana:' de una fecha
    también: lo que trajo es de ANA directo), 'relevo' si el relevo 'ana' está fresco y su latido no es de
    esta tarea; si no, None.
    """
    ventana = timedelta(minutes=relevo_ana.RELEVO_FRESCO_MIN)
    ingesta = relevo = False
    for servicio, ts, resumen, ahora in latidos:
        r = relevo_ana._como_dict(resumen)
        if servicio == "ingesta":
            ingesta = ts is not None and ahora - ts <= ventana and r.get("caudal") is not None
        elif servicio == relevo_ana.SERVICIO:
            relevo = r.get("fuente") != FUENTE and relevo_ana.fresco(ts, r, ahora, ventana)
    return "ingesta" if ingesta else "relevo" if relevo else None


def _rechazos(filas) -> tuple[dict[str, int], dict[str, int]]:
    """De las filas de SQL_RECHAZOS: ({motivo: minutos con rechazos en 24 h}, {motivo: los de la ventana de
    hoy})."""
    total = {motivo: int(n or 0) for motivo, n, _ in filas}
    recientes = {motivo: int(n or 0) for motivo, _, n in filas}
    return dict(sorted(total.items())), recientes


def _umbrales(filas) -> tuple[list[tuple[str, str, int]], list[tuple[str, str]]]:
    """De las filas de SQL_UMBRALES: las estaciones con otros umbrales que mandaron RESPALDO_MIN redes o más
    en 24 h ((estación, río, redes), las de más redes primero) y las que los mandaron RESPALDO_MIN redes en la
    ventana de hoy ((estación, río), en orden): esas quedan sin dato hasta revisarlas."""
    redes: dict[tuple[str, str], int] = {}
    recientes: set[tuple[str, str]] = set()
    for estacion, rio, _, n, n_recientes in filas:
        redes[(estacion, rio)] = max(redes.get((estacion, rio), 0), int(n or 0))
        if int(n_recientes or 0) >= RESPALDO_MIN:
            recientes.add((estacion, rio))
    lista = [(e, r, n) for (e, r), n in redes.items() if n >= RESPALDO_MIN]
    lista.sort(key=lambda u: (-u[2], u[0], u[1]))
    return lista, sorted(recientes)


def al_dia(resumen: dict, ts: datetime | None) -> datetime | None:
    """Desde cuándo vale el latido 'ana' del relevo comunitario: su al_dia_en (con zona horaria) o, si no
    lo trae, su ts. Un latido de otra fuente: su ts."""
    texto = resumen.get("al_dia_en") if isinstance(resumen, dict) and resumen.get("fuente") == FUENTE else None
    if isinstance(texto, str):
        try:
            t = datetime.fromisoformat(texto)
        except ValueError:
            return ts
        return t if t.tzinfo is not None else ts
    return ts


def _vivo(ts: datetime | None, resumen, ahora: datetime) -> bool:
    """El latido 'ana_comunidad' es de los últimos LATIDO_VIVO_MIN minutos (dice cómo están los teléfonos
    ahora)."""
    return ts is not None and ahora - ts <= timedelta(minutes=LATIDO_VIVO_MIN) and isinstance(resumen, dict)


def faltan_telefonos(ts: datetime | None, resumen: dict, ahora: datetime) -> bool:
    """El latido 'ana_comunidad' es de los últimos LATIDO_VIVO_MIN minutos y dice que hoy no bastan los
    teléfonos que mandan el reporte (sin_telefonos): la única vez que el titular y la web lo dicen así."""
    return _vivo(ts, resumen, ahora) and resumen.get("sin_telefonos") is True


def hoy_vacio(ts: datetime | None, resumen: dict, ahora: datetime) -> bool:
    """El latido 'ana_comunidad' es de los últimos LATIDO_VIVO_MIN minutos y dice que el reporte de hoy más
    reciente vino vacío (hoy_vacio): ANA todavía no trae nada de hoy, y que el relevo no esté al día no es una
    falla de nadie (el titular y la web no culpan a SIFEC ni a los teléfonos)."""
    return _vivo(ts, resumen, ahora) and resumen.get("hoy_vacio") is True


def umbrales_por_revisar(ts: datetime | None, resumen: dict, ahora: datetime) -> list[str]:
    """Las estaciones ("Estación (Río)") que el latido 'ana_comunidad' de los últimos LATIDO_VIVO_MIN minutos
    deja sin dato porque les llegan otros umbrales (umbrales): el titular y la web lo dicen."""
    if not _vivo(ts, resumen, ahora) or not isinstance(resumen.get("umbrales"), list):
        return []
    return [r for r in resumen["umbrales"] if isinstance(r, str)]


def _por_fecha(d: dict[date, int]) -> dict[str, int]:
    return {f.isoformat(): n for f, n in sorted(d.items())}


def _listas(lecturas, *campos) -> tuple[list, ...]:
    """Las columnas de `lecturas` (dicts o _Forma) como listas, para los unnest de SQL_DESHACER y
    SQL_PURGA_INUTILES."""
    def valor(x, k):
        v = x[k] if isinstance(x, dict) else getattr(x, k)
        return date.fromisoformat(v) if k == "fecha" and isinstance(v, str) else v
    return tuple([valor(x, k) for x in lecturas] for k in campos)


def _leer_formas(cur, ayer: date, hoy: date):
    """Las filas de SQL_FORMAS con statement_timeout de LIMITE_FORMAS_S, en un savepoint: None si se cortó por
    el tope (cualquier otra falla sigue de largo)."""
    cur.execute(SAVEPOINT_FORMAS)
    cur.execute(SQL_LIMITE, (f"{LIMITE_FORMAS_S}s",))
    antes = cur.fetchone()[0]
    try:
        cur.execute(SQL_FORMAS, (ayer, hoy, ORIGENES_POR_RED, ayer, hoy, CONSENSO_MIN, MARGEN_OMISION_MIN,
                                 MARGEN_OMISION_MIN, MARGEN_OMISION_MIN, VENTANA_HOY_MIN))
        filas = cur.fetchall()
    except Exception as e:
        if getattr(e, "sqlstate", None) != SQLSTATE_CORTADA:
            raise
        cur.execute(VOLVER_FORMAS)   # también deshace el tope
        filas = None
    else:
        cur.execute(SQL_RESTAURAR, (antes,))
    cur.execute(SOLTAR_FORMAS)
    return filas


def actualizar() -> dict:
    """Tarea 'ana_comunidad' (Celery la llama sin argumentos). Devuelve el resumen del latido 'ana_comunidad'
    con "detalle" (lo que no va al latido)."""
    hoy = datetime.now(HORA_PERU).date()
    ayer = hoy - timedelta(days=1)
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_HAY_TABLAS)
        if not cur.fetchone()[0]:
            resumen = {"salto": None, "sin_telefonos": None, "hoy_vacio": None, "umbrales": [], "al_dia_en": None,
                       "caudal": None, "alertas": None, "fallas": ["migracion"], "avisos": [AVISO_SIN_TABLAS]}
            cur.execute(SQL_LATIDO, (SERVICIO, json.dumps(resumen)))
            log.warning("Relevo comunitario de ANA: %s", AVISO_SIN_TABLAS)
            return {**resumen, "detalle": None}
        # sin el candado de la ingesta, lo que ella no escribe (lo que escriba mientras tanto, en la próxima vuelta)
        cur.execute(SQL_ESTACIONES, (ayer,))
        estaciones = max(cur.rowcount, 0)
        cur.execute(SQL_ENVIOS, (ayer, hoy))
        buzon = _buzon(cur.fetchall(), ayer, hoy)
        formas = _leer_formas(cur, ayer, hoy)
        lento = formas is None
        consenso = confirmar(formas or [])
        cur.execute(SQL_RECHAZOS, (VENTANA_HOY_MIN,))
        rechazos, recientes = _rechazos(cur.fetchall())
        cur.execute(SQL_UMBRALES, (VENTANA_HOY_MIN,))
        umbral, revisar = _umbrales(cur.fetchall())
        # el buzón lleno, antes de decidir: la RPC guarda esos envíos sin sus votos ni lo visto, así que no
        # confirman nada nuevo, y la pasada cuenta como no respondida (solo las subidas en el acto)
        cur.execute(SQL_CUENTA)
        _, bytes_votos, envios_guardados = cur.fetchone() or (0, 0, 0)
        lleno = ((bytes_votos or 0) >= TECHO_BYTES or (envios_guardados or 0) >= TECHO_ENVIOS
                 or recientes.get("lleno", 0) > 0)
        # lo que se escribe, en serie con la ingesta y el relevo 'ana'; con el candado, los latidos que deciden
        # el salto (los escriben con este mismo candado: lo que escribieron mientras se armaban las formas se ve)
        cur.execute(guardar.SQL_CANDADO)
        cur.execute(SQL_LATIDOS)
        salto = _salto(cur.fetchall())
        if salto is not None:
            revisar = []   # ANA directo pone sus umbrales al día: aquí no se decide ni queda nada sin dato
        bloqueadas = {f"{e} ({r})" for e, r in revisar}
        deshechas = 0
        if consenso.disputadas:
            cur.execute(SQL_DESHACER, _listas(consenso.disputadas, "estacion", "rio", "fecha", "hora"))
            deshechas = max(cur.rowcount, 0)
        confirmadas = {f: len(consenso.reportes.get(f, [])) for f in (ayer, hoy)}
        caudal = alertas = None
        respondio = False
        decision = Decision()
        fallas: list[str] = []
        avisos: list[str] = []
        if salto is None and not lento:
            cur.execute(SQL_MANDADAS, (ayer, hoy, CONSENSO_MIN))
            mandadas = {fecha: int(n) for fecha, n in cur.fetchall()}
            p = recolectar.recolectar_ana_comunidad(_reporte(consenso, buzon.redes, mandadas, hoy))
            respondio = p.caudales is not None and not lleno
            cur.execute(SQL_GUARDADAS, (ayer,))
            guardadas, de_comunidad = {}, set()
            for estacion, rio, fecha, hora, origen in cur.fetchall():
                guardadas[(estacion, rio)] = (fecha, hora)
                if origen == FUENTE:
                    de_comunidad.add((estacion, rio))
            cur.execute(SQL_NIVELES)
            niveles: dict[str, int] = {}
            de_uno = set()
            for referencia, nivel, detalle_alerta in cur.fetchall():
                niveles[referencia] = max(niveles.get(referencia, 0), _RANGO.get(nivel, 0))
                if guardar.DETALLE_UN_TELEFONO in (detalle_alerta or ""):
                    de_uno.add(referencia)
            decision = decidir(consenso, guardadas, niveles, solo_subidas=not respondio, hoy=hoy,
                               bloqueadas=bloqueadas, de_comunidad=de_comunidad, de_uno=de_uno)
            # las estaciones con otros umbrales que no subieron recién: sin dato
            sin_dato = [(e, r) for e, r in revisar if f"{e} ({r})" not in decision.caudal_ok]
            if sin_dato:
                cur.execute(SQL_SIN_DATO, ([e for e, _ in sin_dato], [r for _, r in sin_dato], ayer, ayer))
                deshechas += max(cur.rowcount, 0)
            avisos_ana: list[str] = []
            if respondio or decision.caudal_ok:
                q = Pasada(caudales=decision.caudales, caudal_ok=decision.caudal_ok,
                           alertas_caudal=decision.alertas)
                caudal, alertas, avisos_ana = guardar.escribir_ana(cur, q, comunidad=True,
                                                                   conservar=decision.conservar,
                                                                   vencidas=respondio)
            fallas, avisos = list(p.fallas), p.avisos + avisos_ana
            if decision.atrasadas:
                avisos.append(f"ana: {decision.atrasadas} estaciones ya tenían una lectura más nueva que la de "
                              "este reporte: sus alertas no se tocaron")
        if consenso.excluidas:
            avisos.append(f"ana: {len(consenso.excluidas)} estaciones con lecturas en disputa: se quedan como "
                          "estaban hasta que los teléfonos coincidan")
        for estacion, rio, n in umbral[:MAX_DISPUTADAS]:
            avisos.append(f"ana: {estacion} ({rio}): en las últimas 24 h llegaron otros umbrales que los que "
                          f"SIFEC conoce, desde {n} redes distintas; esas filas no se usan hasta revisar la "
                          "estación")
        if respondio:
            cur.execute(SQL_LATIDO, (relevo_ana.SERVICIO, json.dumps({
                "caudal": caudal, "alertas": alertas, "fechas": p.ana_fechas, "fallas": fallas,
                "avisos": avisos, "fuente": FUENTE,
                "al_dia_en": buzon.al_dia_en.isoformat() if buzon.al_dia_en else None})))
        purgados = {"votos": 0, "vistas": 0, "envios": 0, "sales": 0, "rechazos": 0, "umbrales": 0}
        maduras = _maduras(consenso, hoy)
        if maduras:
            cur.execute(SQL_PURGA_INUTILES, (*_listas(maduras, "estacion", "rio", "fecha", "hora", "confirmada_en"),
                                             MARGEN_OMISION_MIN))
            purgados["votos"] += max(cur.rowcount, 0)
        cur.execute(SQL_PURGA_VOTOS, (ayer, PURGA_DIAS))
        purgados["votos"] += max(cur.rowcount, 0)
        cur.execute(SQL_PURGA_VISTAS, (ayer, PURGA_DIAS))
        purgados["vistas"] = max(cur.rowcount, 0)
        cur.execute(SQL_PURGA_ENVIOS, (ayer, PURGA_DIAS))
        purgados["envios"] = max(cur.rowcount, 0)
        cur.execute(SQL_PURGA_SALES, (ayer,))
        purgados["sales"] = max(cur.rowcount, 0)
        cur.execute(SQL_PURGA_RECHAZOS, (PURGA_DIAS,))
        purgados["rechazos"] = max(cur.rowcount, 0)
        cur.execute(SQL_PURGA_UMBRALES, (PURGA_DIAS,))
        purgados["umbrales"] = max(cur.rowcount, 0)
        cur.execute(SQL_CUENTA)   # después de la purga, para el detalle
        votos, _, envios_guardados = cur.fetchone() or (0, 0, 0)
        if lleno:
            fallas.append("buzon_lleno")
        if lento:
            fallas.append("buzon_lento")
        if recientes.get("limite_global", 0) > 0:
            fallas.append("limite_global")
        if revisar:
            fallas.append("umbrales")
        # lo que no deja confirmar y es nuestro (SIFEC no entiende lo que mandan), no que falten teléfonos
        no_calza = (any(recientes.get(m, 0) > 0 for m in RECHAZOS_PROPIOS) or bool(revisar)
                    or any(n >= CONSENSO_MIN for n in buzon.sin_calzar.values()))
        falta_hoy = buzon.redes[hoy] < CONSENSO_MIN
        if falta_hoy and no_calza:
            fallas.append("rechazos")
        propio = lleno or lento or any(recientes.get(m, 0) > 0 for m in LIMITES_PROPIOS) or no_calza
        resumen = {
            "salto": salto,
            "sin_telefonos": falta_hoy and not propio and not buzon.hoy_vacio,
            "hoy_vacio": buzon.hoy_vacio,
            "umbrales": sorted(bloqueadas),
            "al_dia_en": buzon.al_dia_en.isoformat() if buzon.al_dia_en else None,
            "caudal": caudal,
            "alertas": alertas,
            "fallas": fallas,
            "avisos": avisos,
        }
        cur.execute(SQL_LATIDO, (SERVICIO, json.dumps(resumen)))
    detalle = {
        "envios": _por_fecha(buzon.envios),
        "redes": _por_fecha(buzon.redes),
        "votos": votos,
        "envios_guardados": envios_guardados,
        "confirmadas": _por_fecha(confirmadas),
        "rechazos": rechazos,
        "deshechas": deshechas,
        "subidas": decision.subidas,
        "esperan": decision.esperan,
        "purgados": purgados,
        "estaciones": estaciones,
    }
    if consenso.disputadas:
        log.warning("Relevo comunitario de ANA: %d lecturas en disputa (%d deshechas): %s", len(consenso.disputadas),
                    deshechas, ", ".join(f"{d['estacion']} ({d['rio']}) {d['fecha']} {d['hora']} [{d['motivo']}]"
                                         for d in consenso.disputadas[:MAX_DISPUTADAS]))
    log.info("Relevo comunitario de ANA, detalle: %s", detalle)
    if salto:
        log.info("Relevo comunitario de ANA: no hace falta (%s al día): %s", salto, resumen)
    elif lento:
        log.warning("Relevo comunitario de ANA: las formas no alcanzaron a armarse en %d s, no se decidió nada: %s",
                    LIMITE_FORMAS_S, resumen)
    elif caudal is None:
        log.warning("Relevo comunitario de ANA: sin bastantes teléfonos o sin reporte completo, no se escribió "
                    "nada de ANA: %s", resumen)
    elif fallas:
        log.warning("Relevo comunitario de ANA con fallas parciales: %s", resumen)
    else:
        log.info("Relevo comunitario de ANA OK: %s", resumen)
    return {**resumen, "detalle": detalle}


if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s %(message)s")
    actualizar()
