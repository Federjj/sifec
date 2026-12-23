-- Relevo comunitario de ANA (22-12-2026): los teléfonos con la app SIFEC le mandan a la base los
-- caudales que leyeron de ANA.
--
-- snirh.ana.gob.pe solo atiende conexiones desde el Perú: el worker, en Railway (EE. UU.), no la lee desde
-- el 02-12-2026 (medido otra vez el 22-12) y la última lectura de lectura_caudal es del 19-12. Los teléfonos
-- de la gente sí llegan a ANA (la app la lee para su propia pantalla) y le mandan cada reporte a la RPC
-- relevo_ana. Nada de lo que llega se muestra tal cual: cada fila queda como un voto de su origen (o como
-- visto), y la tarea 'ana_comunidad' del worker pasa a lectura_caudal solo las lecturas que mandaron igual al
-- menos dos redes distintas, sin otras dos en contra (backend/ingesta/relevo_comunidad.py tiene la regla
-- entera).
--
--   relevo_ana(p_fecha, p_filas, p_version)  (función; la llaman anon y authenticated por el Data API)
--                             recibe el reporte de ANA de una fecha (hoy o ayer, hora de Perú) tal como lo
--                             leyó el teléfono y guarda un voto por cada fila que calza con una estación
--                             conocida. Responde {"ok": true, "nuevos": n}, {"ok": true, "repetido": true}
--                             (ningún voto nuevo) o {"ok": false, "motivo": m} con m: fuera_del_peru, fecha,
--                             tamano, formato, limite, limite_red, limite_global o lleno (con limite_red,
--                             limite_global o lleno por los votos nuevos, el envío se guarda igual, sin votos
--                             nuevos; con lleno por el techo de envíos, no). Un rechazo nunca es un error.
--   privado.relevo_ana_voto   un voto por (fecha, estacion, rio, hora, red, origen): un origen vota una sola
--                             vez por lectura y una red, un solo valor. Guarda solo lo que el worker usa de un
--                             voto: el valor como número
--                             (null si ANA no lo trae) y la tendencia (Ascendente, Descendente o Estable;
--                             otra cosa, null), con la red del origen, cuándo llegó (recibido) y la última vez
--                             que ese origen la mandó como la más nueva de su estación (visto). Los nombres,
--                             el departamento, la provincia, la unidad, los umbrales y las coordenadas son los
--                             de privado.ana_estacion: lo que manda un teléfono no los cambia.
--   privado.relevo_ana_vista  lo que llegó de una estación conocida sin ser un voto (una hora nueva de más,
--                             otro valor para una hora que su red ya votó, una fila que no calza o los votos
--                             que no entraron por un límite): de cada (fecha, estacion, rio, red, origen), la
--                             hora más nueva que mandó así y la última vez (visto). Así el worker no cuenta en
--                             contra de una lectura a quien sí la vio.
--   privado.relevo_ana_envio  un envío aceptado, aunque no deje votos nuevos: para los límites y para saber
--                             qué redes mandaron cada fecha. filas (las recibidas), votos_nuevos y
--                             descartadas (no calzaron, con un número ilegible, de una hora que todavía no
--                             llega, con otros umbrales o la misma estación otra vez). con_ayer, solo en un
--                             reporte de hoy vacío ("[]": de madrugada ANA todavía no trae nada de hoy): si la
--                             misma red mandó el de ayer con filas que calzaron en las 2 h anteriores (con la
--                             sal de ayer, sin guardar la red de ayer), para que el worker lo cuente.
--   privado.relevo_ana_rechazo  una marca por minuto y motivo en que la RPC rechazó algo (los motivos de la
--                             respuesta y 'fila': filas de estaciones conocidas que no se pudieron usar), sin
--                             contar cuántas: un rechazo escribe a lo más una fila por minuto. Sin la IP ni el
--                             origen.
--   privado.relevo_ana_umbral las estaciones conocidas que llegaron con otros umbrales: una marca por hora,
--                             fecha, estación y red (no por fila), a lo más 2 por hora, fecha y estación (el
--                             worker solo necesita saber si las mandan dos redes o más).
--   privado.ana_estacion      las estaciones de ANA que SIFEC ya conoce, con sus coordenadas, umbrales,
--                             departamento, provincia y unidad. Se siembra aquí con la última lectura de cada
--                             (estacion, rio) de lectura_caudal; después la mantiene el worker con las lecturas
--                             que entran a lectura_caudal (los votos nunca cambian nada de una estación). Una
--                             estación nueva de ANA queda fuera hasta que una persona la agregue; si ANA le
--                             cambia los umbrales, sus filas se descartan (y se cuentan como 'umbral') hasta
--                             que una lectura de ANA directa o una persona los ponga al día.
--   privado.relevo_sal        una sal al azar (32 bytes) por fecha de reporte, creada con el primer envío de
--                             esa fecha. El worker borra las de antes de ayer junto con sus votos y envíos:
--                             después ya no se puede saber de qué conexión salió un hash.
--   privado.relevo_ana_cuenta una fila: cuántos votos, cuántos bytes de votos y vistos y cuántos envíos hay
--                             guardados, para los techos sin contarlos en cada llamada. La llevan tres
--                             triggers de cada una de las tablas de votos, vistos y envíos (insert, delete y
--                             truncate): la purga del worker la baja sola.
--   lectura_caudal.origen     'comunidad' en las lecturas que escribió el relevo comunitario; null en las de
--                             ANA directa (la ingesta o el relevo 'ana') y en las de antes. caudal_actual la
--                             trae al final.
--   privado.relevo_ana_texto, _num, _legible, _tendencia, _cerca, _ya_paso, _rechazar y _contar: funciones de
--                             ayuda de la RPC y el trigger de la cuenta. Las de una sola expresión (texto,
--                             número, legible, tendencia, cerca y ya_paso) no fijan search_path, para que
--                             Postgres las pueda poner dentro de la consulta de la RPC en vez de llamarlas
--                             fila por fila: por eso nombran todo con su esquema (pg_catalog, privado), y solo
--                             el dueño las puede llamar. Ninguna tabla ni función del esquema privado tiene
--                             permisos fuera del dueño (el Data API no expone ese esquema).
--
-- Defensas, en el orden en que la RPC las revisa:
--   1. Solo desde el Perú: cf-ipcountry = 'PE' en request.headers. Esas cabeceras (y cf-connecting-ip) las
--      pone Cloudflare: el cliente no las elige. Sin ellas, la llamada cuenta como de afuera.
--   2. p_fecha es hoy o ayer (Perú); p_filas es una lista de 0 a 200 objetos de hasta 100 kB (un reporte
--      real trae 130 a 160 filas), cada uno con ESTACION, VALOR y HORA 'HH:MM'. Una sola fila sin esa forma
--      rechaza el envío entero, como ana.filas_del_reporte rechaza un reporte entero.
--   3. Límites, en serie con un candado por red (dos llamadas de la misma red a la vez no se cuelan): 6
--      envíos por hora por origen (de su red) y 60 por hora por red, de la misma fecha de reporte (el origen y
--      la red cambian con ella), y un techo de 200 000 envíos guardados.
--   4. Solo estaciones conocidas. De cada estación, la fila de hora más nueva del envío (entre iguales, la
--      primera), y solo si tiene el mismo nombre y río (sin espacios al borde), está a 500 m o menos de sus
--      coordenadas, trae los mismos umbrales leídos como número y el valor legible. Un número vale solo si es
--      vacío, una marca de "sin dato" de ana._num o un decimal simple: lo que Python podría leer distinto
--      ('1_000', 'nan', 'inf', cifras arábigas) se descarta. Y una hora que ya pasó, sin holgura: una lectura
--      "de las 23:59" de hoy no puede quedar antes de tiempo como la última del día. Esto se revisa antes del
--      candado de todos: lo que va en serie entre todos es corto.
--   5. Una red vota un solo valor por lectura: si ya votó esa hora con otro valor, la fila queda como vista.
--      Una hora nueva para la red: cada origen suma a lo más una por estación en cada hora de reloj (si ya votó
--      otra hora de esa estación en la hora en curso, la fila queda como vista) y su red, tres. ANA publica
--      cada hora; así nadie puede ir corriendo la hora de una estación cada pocos minutos para que nunca se
--      decida, ni un teléfono le gana la hora a los demás de su red.
--   6. Lo que el origen ya había votado solo se anota como visto otra vez (no gasta nada). Lo demás de una
--      estación conocida con su hora ya pasada queda en privado.relevo_ana_vista. Solo si el envío trae votos
--      nuevos: 2 000 votos nuevos por hora por red y, en serie para todos, 40 000 por hora entre todos, salvo
--      los primeros 500 de cada red en la hora (una red con pocos teléfonos nunca queda afuera); si un límite
--      no deja, el envío se guarda igual, sin votos nuevos (sus filas quedan como vistas). Un envío vacío,
--      repetido o que no calza no gasta nada. Un techo de 32 MiB de votos y vistos guardados (lleno: no entra
--      nada nuevo, ni votos ni vistos, hasta que el worker purgue; un envío con votos nuevos se guarda igual,
--      con lo que el origen ya había votado anotado como visto otra vez, y responde lleno: así cuenta en lo
--      que mandó su red y, sin sus votos, contradice lo más nuevo, y el worker decide como si la pasada no
--      respondiera). Cada rechazo, de cualquier paso, deja una marca por minuto y motivo en
--      privado.relevo_ana_rechazo: rechazar escribe a lo más una vez por minuto (insert ... on conflict do
--      nothing), no una vez por llamada.
-- La IP nunca se guarda: origen = los 8 primeros bits del HMAC-SHA256 de la IP (de una IPv6, de su /64: un
-- teléfono cambia de dirección dentro de su /64) con la sal de la fecha del reporte; red = los 16 primeros
-- bits del HMAC de los 3 primeros octetos de una IPv4 (/24) o los 3 primeros grupos de una IPv6 (/48). Una
-- IPv4 escrita como IPv6 (::ffff:a.b.c.d) cuenta como esa IPv4. El consenso cuenta redes, no orígenes.
-- Pocos bits a propósito: sin la sal, un hash no dice nada. La sal solo la lee el dueño y se borra a los 2
-- días; aun con ella en la mano, una red calza con cientos de /24 (entre las del Perú, casi siempre con una
-- sola) y su origen, con una o dos IP de esa /24, no con una sola (en datos móviles, además, una IP la
-- comparten muchos teléfonos). Nada une los hashes de dos fechas: cada una tiene su sal y de un "[]" de hoy
-- solo se guarda si su red mandó el de ayer (con_ayer), no cuál era. Dos orígenes o dos redes pueden caer en el mismo número; un choque solo junta lo que se cuenta y
-- queda del lado seguro: dos redes que chocan son una sola para confirmar (cuesta más, nunca menos) y
-- comparten sus límites; para contradecir, el worker mira cada origen por su lado, así que un choque tampoco
-- le quita a nadie su voto en contra. Dos orígenes de la misma red que chocan votan como uno solo (con 8 bits,
-- 1 de cada 256 pares de teléfonos de la misma /24).
-- El contrato con la app (lo que la regla del worker necesita de ella; el mismo texto en el comment on function
-- de relevo_ana, en el docstring de backend/ingesta/relevo_comunidad.py y en su REENVIO_MIN):
--   1. La app lee el reporte de ANA de hoy y lo manda mientras está abierta y en pantalla: al abrir y después
--      cada hora (no antes de 50 min desde su último envío de esa fecha), aunque no haya cambiado y aunque el
--      servidor ya tenga datos al día por los teléfonos. Solo deja de leer para el relevo si ANA directo (el
--      latido 'ana') está al día: un latido 'ana' sin fuente 'comunidad' y sin fallas, o uno 'ingesta', con
--      caudal y de los últimos 90 min (lo que hace saltar a la tarea ana_comunidad).
--   2. Antes del de hoy manda el de ayer si el de hoy viene vacío ("[]") o si no mandó el de ayer en las
--      últimas 6 h.
--   3. Como mucho 6 envíos por hora por teléfono, con p_version = la versión de la app. Un rechazo no se
--      reintenta en esa hora.
--   4. Con la app cerrada no manda nada (un relevo en segundo plano es una decisión abierta).
-- Lo que queda: alguien con conexiones de dos o más redes del Perú puede inventar una lectura que otras dos
-- redes no contradigan, si acierta una estación real con sus coordenadas y umbrales y se adelanta a los
-- teléfonos de esa hora; cuando otras dos redes la contradicen (con otro valor, o mandando el reporte de esa
-- fecha sin esa estación a esa hora o después, pasado el margen del worker), queda en disputa. El worker
-- solo escribe en el acto lo que sube el nivel de una estación; lo demás, recién cuando madura sin que nadie
-- lo contradiga o cuando la vieron todas las redes que venían mandando el reporte salvo a lo más una
-- (backend/ingesta/relevo_comunidad.py). Si nadie más manda el reporte, nadie la contradice: es el riesgo del
-- diseño. Con la app cerrada no se manda nada: de noche, con pocos teléfonos abiertos, el relevo es más débil
-- (menos redes para confirmar y para contradecir). Un teléfono de esa persona en la misma /24 (o la misma /48,
-- o detrás de la misma IP) que otros puede ganarles el valor de una hora de su red, y también callar a esa
-- red: el worker mira de cada red solo sus 8 orígenes más recientes, así que con 8 orígenes tapa a los
-- honestos de esa red; y los límites de envíos (6 por hora por origen y 60 por red) rechazan antes de guardar
-- el envío, así que gastando esos 60 envíos por hora deja a esa red fuera de lo que se mandó. Una red callada
-- ni confirma ni contradice: con exactamente dos redes honestas, callar una deja una sola en contra y una
-- bajada inventada madura. Con el buzón lleno no se confirma nada nuevo hasta la purga (una crecida real que
-- llega por los teléfonos espera), y pocas redes pueden llenarlo para todos.
--
-- La purga (votos, vistos, envíos y sales de antes de ayer o de hace más de 2 días, marcas de rechazo y de
-- umbral de hace más de 2 días y los votos de horas que ya no hacen falta) la hace la tarea del worker, no la
-- RPC.
--
-- Agrega objetos nuevos; de lo que ya existía, solo la columna origen de lectura_caudal (nula y sin valor por
-- defecto: no reescribe la tabla) y caudal_actual con esa columna al final. De lectura_caudal además lee,
-- una vez, para la siembra. Si algo la tuviera tomada, lock_timeout corta la migración a los 5 s en vez de
-- hacerla esperar. Idempotente: se puede volver a correr (no cambia las sales, la cuenta ni lo que el worker
-- ya puso en ana_estacion; eso sí, vuelve a tomar un instante las tablas, así que mejor cuando no haya
-- envíos).
--
-- Aplicar con psql en una sola transacción (si algo falla, no queda nada a medias):
--   psql "$SUPABASE_DB_URL" -1 -v ON_ERROR_STOP=1 -f supabase/migrations/20261222220000_relevo_ana_comunidad.sql
-- Prueba en seco (todo adentro de una transacción que se deshace):
--   psql "$SUPABASE_DB_URL" -X -v ON_ERROR_STOP=1 -c begin \
--     -f supabase/migrations/20261222220000_relevo_ana_comunidad.sql -c rollback
-- Prueba en un Postgres de docker, sin red: supabase/pruebas/relevo_ana.sql (cómo correrla, en su encabezado).

set local lock_timeout = '5s';

create schema if not exists privado;
revoke all on schema privado from public, anon, authenticated;

-- De quién es cada lectura: el worker deshace (deja sin dato) solo las del relevo comunitario que quedaron en
-- disputa.
alter table public.lectura_caudal add column if not exists origen text;
create or replace view public.caudal_actual with (security_invoker = true) as
select distinct on (estacion, rio)
  estacion, rio, departamento, provincia, fecha, hora, valor, unidad,
  umbral_alerta, umbral_emergencia, tendencia, estado, lat, lon, ts_captura, origen
from public.lectura_caudal
where fecha >= (now() at time zone 'America/Lima')::date - 1
order by estacion, rio, fecha desc, hora desc;

create table if not exists privado.relevo_sal (
  fecha  date primary key,                      -- la fecha del reporte (p_fecha)
  sal    bytea not null check (octet_length(sal) = 32),
  creada timestamptz not null default now()
);

create table if not exists privado.ana_estacion (
  estacion          text not null,               -- como en lectura_caudal: 'Palmales', 'Enapu Perú'
  rio               text not null,               -- como en lectura_caudal ('' si ANA no lo trae), con sus
                                                 -- espacios duros (U+00A0) si los tiene, como el de Amaru Mayu
  lat               double precision,
  lon               double precision,
  umbral_alerta     double precision,            -- null: ANA no lo publica ('s.d.')
  umbral_emergencia double precision,
  departamento      text,                        -- como en lectura_caudal: 'Tumbes', 'Áncash'
  provincia         text,
  unidad            text,                        -- 'm³/s' o 'm'
  actualizada       timestamptz default now(),
  primary key (estacion, rio)
);
-- Siembra: la última lectura de cada estación (manda la más nueva: los umbrales cambian de temporada).
insert into privado.ana_estacion (estacion, rio, lat, lon, umbral_alerta, umbral_emergencia, departamento,
                                  provincia, unidad)
select distinct on (c.estacion, coalesce(c.rio, ''))
       c.estacion, coalesce(c.rio, ''), c.lat, c.lon, c.umbral_alerta, c.umbral_emergencia, c.departamento,
       c.provincia, c.unidad
from public.lectura_caudal c
where c.estacion <> ''
order by c.estacion, coalesce(c.rio, ''), c.fecha desc, c.hora desc, c.id desc
on conflict (estacion, rio) do nothing;

create table if not exists privado.relevo_ana_envio (
  id           bigint generated always as identity primary key,
  recibido     timestamptz not null default now(),
  fecha        date not null,                  -- p_fecha: hoy o ayer (Perú)
  origen       int not null check (origen between 0 and 255),      -- 8 bits del HMAC de la IP con la sal
  red          int not null check (red between 0 and 65535),       -- 16 bits del HMAC de su /24 o /48
  con_ayer     boolean not null default false,  -- un "[]" de hoy de una red que mandó el de ayer en las 2 h antes
  version      text check (char_length(version) <= 20),            -- p_version: la versión de la app
  filas        int not null check (filas between 0 and 200),       -- las recibidas
  votos_nuevos int not null check (votos_nuevos >= 0),
  descartadas  int not null default 0 check (descartadas >= 0),    -- no calzaron, ilegibles, futuras o repetidas
  check (votos_nuevos + descartadas <= filas)
);
create index if not exists relevo_ana_envio_recibido_idx on privado.relevo_ana_envio (recibido);
create index if not exists relevo_ana_envio_origen_idx on privado.relevo_ana_envio (red, origen, recibido);
create index if not exists relevo_ana_envio_red_idx on privado.relevo_ana_envio (red, recibido);
create index if not exists relevo_ana_envio_fecha_idx on privado.relevo_ana_envio (fecha, recibido);

create table if not exists privado.relevo_ana_voto (
  fecha     date not null,                     -- la del reporte (p_fecha)
  estacion  text not null,                     -- los de privado.ana_estacion
  rio       text not null,
  hora      text not null check (hora ~ '^([01][0-9]|2[0-3]):[0-5][0-9]$'),   -- hora de Perú
  origen    int not null check (origen between 0 and 255),
  red       int not null check (red between 0 and 65535),
  valor     double precision,                  -- null: ANA no lo trae ('s.d.' o vacío)
  tendencia text check (tendencia in ('Ascendente', 'Descendente', 'Estable')),
  recibido  timestamptz not null default now(),   -- la primera vez que ese origen la mandó
  visto     timestamptz not null default now(),   -- la última vez que la mandó como la más nueva de su estación
  primary key (fecha, estacion, rio, hora, red, origen)
);

create table if not exists privado.relevo_ana_vista (
  fecha    date not null,                      -- la del reporte (p_fecha)
  estacion text not null,                      -- los de privado.ana_estacion
  rio      text not null,
  red      int not null check (red between 0 and 65535),
  origen   int not null check (origen between 0 and 255),
  hora     text not null,                      -- la hora más nueva que mandó sin que fuera voto ('HH:MM')
  visto    timestamptz not null default now(), -- la última vez
  primary key (fecha, estacion, rio, red, origen)
);

create table if not exists privado.relevo_ana_rechazo (
  minuto timestamptz not null,                 -- el minuto en que llegó el primero
  motivo text not null,                        -- los de la respuesta o 'fila'
  primary key (minuto, motivo)
);

create table if not exists privado.relevo_ana_umbral (
  hora     timestamptz not null,               -- la hora en punto en que llegaron
  fecha    date not null,                      -- la del reporte (la red cambia con su sal)
  estacion text not null,                      -- la estación conocida
  rio      text not null,
  red      int not null check (red between 0 and 65535),
  primary key (hora, fecha, estacion, rio, red)
);

create table if not exists privado.relevo_ana_cuenta (
  id     smallint primary key default 1 check (id = 1),   -- una sola fila
  votos  bigint not null default 0 check (votos >= 0),
  bytes  bigint not null default 0 check (bytes >= 0),    -- ver abajo cómo se cuentan
  envios bigint not null default 0 check (envios >= 0)
);
-- Los bytes de un voto: 72 por la fila (cabecera, fecha, origen, red, valor, recibido y visto) más los bytes
-- de sus textos; los de un visto, igual sin la tendencia. Se cuentan igual al guardarlos y al borrarlos, sin
-- depender de cómo Postgres arme la fila en cada consulta (pg_column_size de la fila entera cambia según el
-- plan).
insert into privado.relevo_ana_cuenta (id, votos, bytes, envios)
select 1, count(*),
       coalesce(sum(72 + octet_length(v.estacion) + octet_length(v.rio) + octet_length(v.hora)
                    + coalesce(octet_length(v.tendencia), 0)), 0)
       + (select coalesce(sum(72 + octet_length(s.estacion) + octet_length(s.rio) + octet_length(s.hora)), 0)
            from privado.relevo_ana_vista s),
       (select count(*) from privado.relevo_ana_envio)
from privado.relevo_ana_voto v
where not exists (select 1 from privado.relevo_ana_cuenta)
on conflict (id) do nothing;

-- La cuenta sigue a las tablas de votos, vistos y envíos con un trigger por sentencia (con las filas de la
-- sentencia: una purga de miles de votos es un solo update). Lo que cambia visto, o la hora de un visto
-- (siempre 'HH:MM'), no cambia los bytes. Vaciar una de las dos tablas de bytes deja los de la otra.
create or replace function privado.relevo_ana_contar()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
  if tg_relid = 'privado.relevo_ana_envio'::regclass then
    if tg_op = 'INSERT' then
      update privado.relevo_ana_cuenta set envios = envios + (select count(*) from nuevos) where id = 1;
    elsif tg_op = 'DELETE' then
      update privado.relevo_ana_cuenta set envios = greatest(envios - (select count(*) from borrados), 0)
       where id = 1;
    else   -- TRUNCATE
      update privado.relevo_ana_cuenta set envios = 0 where id = 1;
    end if;
  elsif tg_relid = 'privado.relevo_ana_vista'::regclass then
    if tg_op = 'INSERT' then
      update privado.relevo_ana_cuenta
         set bytes = bytes + (select coalesce(sum(72 + octet_length(n.estacion) + octet_length(n.rio)
                                                  + octet_length(n.hora)), 0)
                                from nuevos n)
       where id = 1;
    elsif tg_op = 'DELETE' then
      update privado.relevo_ana_cuenta
         set bytes = greatest(bytes - (select coalesce(sum(72 + octet_length(b.estacion) + octet_length(b.rio)
                                                           + octet_length(b.hora)), 0)
                                         from borrados b), 0)
       where id = 1;
    else   -- TRUNCATE
      update privado.relevo_ana_cuenta
         set bytes = (select coalesce(sum(72 + octet_length(v.estacion) + octet_length(v.rio) + octet_length(v.hora)
                                          + coalesce(octet_length(v.tendencia), 0)), 0)
                        from privado.relevo_ana_voto v)
       where id = 1;
    end if;
  elsif tg_op = 'INSERT' then
    update privado.relevo_ana_cuenta
       set votos = votos + (select count(*) from nuevos),
           bytes = bytes + (select coalesce(sum(72 + octet_length(n.estacion) + octet_length(n.rio)
                                                + octet_length(n.hora) + coalesce(octet_length(n.tendencia), 0)), 0)
                              from nuevos n)
     where id = 1;
  elsif tg_op = 'DELETE' then
    update privado.relevo_ana_cuenta
       set votos = greatest(votos - (select count(*) from borrados), 0),
           bytes = greatest(bytes - (select coalesce(sum(72 + octet_length(b.estacion) + octet_length(b.rio)
                                                         + octet_length(b.hora)
                                                         + coalesce(octet_length(b.tendencia), 0)), 0)
                                       from borrados b), 0)
     where id = 1;
  else   -- TRUNCATE
    update privado.relevo_ana_cuenta
       set votos = 0,
           bytes = (select coalesce(sum(72 + octet_length(s.estacion) + octet_length(s.rio) + octet_length(s.hora)), 0)
                      from privado.relevo_ana_vista s)
     where id = 1;
  end if;
  return null;
end $$;
create or replace trigger relevo_ana_voto_contar_nuevos after insert on privado.relevo_ana_voto
  referencing new table as nuevos for each statement execute function privado.relevo_ana_contar();
create or replace trigger relevo_ana_voto_contar_borrados after delete on privado.relevo_ana_voto
  referencing old table as borrados for each statement execute function privado.relevo_ana_contar();
create or replace trigger relevo_ana_voto_contar_vaciado after truncate on privado.relevo_ana_voto
  for each statement execute function privado.relevo_ana_contar();
create or replace trigger relevo_ana_vista_contar_nuevos after insert on privado.relevo_ana_vista
  referencing new table as nuevos for each statement execute function privado.relevo_ana_contar();
create or replace trigger relevo_ana_vista_contar_borrados after delete on privado.relevo_ana_vista
  referencing old table as borrados for each statement execute function privado.relevo_ana_contar();
create or replace trigger relevo_ana_vista_contar_vaciado after truncate on privado.relevo_ana_vista
  for each statement execute function privado.relevo_ana_contar();
create or replace trigger relevo_ana_envio_contar_nuevos after insert on privado.relevo_ana_envio
  referencing new table as nuevos for each statement execute function privado.relevo_ana_contar();
create or replace trigger relevo_ana_envio_contar_borrados after delete on privado.relevo_ana_envio
  referencing old table as borrados for each statement execute function privado.relevo_ana_contar();
create or replace trigger relevo_ana_envio_contar_vaciado after truncate on privado.relevo_ana_envio
  for each statement execute function privado.relevo_ana_contar();

-- Un texto de una fila sin espacios al borde (espacio, tabulador, saltos de línea y el espacio duro U+00A0,
-- que str.strip de ana.py también quita); vacío o null de JSON: null.
create or replace function privado.relevo_ana_texto(texto text)
returns text
language sql
immutable
parallel safe
as $$
  select nullif(pg_catalog.btrim(texto, E' \t\n\r\f\u000b\u00a0'), '')
$$;

-- Un número de una fila (con espacios al borde), solo si tiene la forma de un decimal simple (signo, punto y
-- exponente de hasta 2 cifras opcionales; hasta 40 caracteres): con esa forma, float() de Python (ana._num)
-- lee exactamente el mismo número. Lo demás es null. Nunca lanza un error.
create or replace function privado.relevo_ana_num(texto text)
returns double precision
language sql
immutable
parallel safe
as $$
  select case when pg_catalog.char_length(privado.relevo_ana_texto(texto)) <= 40
               and privado.relevo_ana_texto(texto) ~ '^[+-]?([0-9]+[.]?[0-9]*|[.][0-9]+)([eE][+-]?[0-9]{1,2})?$'
              then privado.relevo_ana_texto(texto)::double precision end
$$;

-- Si un número de una fila se lee sin dudas: vacío, una marca de "sin dato" de ana._num ('s.d.', 'sd',
-- 'n.d.', 'nd' o 'null', en mayúsculas o minúsculas) o un número de relevo_ana_num. Otra cosa ('600 m',
-- '1_000', 'nan', un espacio de Unicode que no se quitó) no: Python podría leerla distinto que la RPC.
create or replace function privado.relevo_ana_legible(texto text)
returns boolean
language sql
immutable
parallel safe
as $$
  select privado.relevo_ana_texto(texto) is null
      or pg_catalog.lower(privado.relevo_ana_texto(texto)) in ('s.d.', 'sd', 'n.d.', 'nd', 'null')
      or privado.relevo_ana_num(texto) is not null
$$;

-- La tendencia de una fila con la forma de ANA (Ascendente, Descendente o Estable, sin importar mayúsculas);
-- otra cosa, null.
create or replace function privado.relevo_ana_tendencia(texto text)
returns text
language sql
immutable
parallel safe
as $$
  select case pg_catalog.lower(privado.relevo_ana_texto(texto))
           when 'ascendente' then 'Ascendente' when 'descendente' then 'Descendente' when 'estable' then 'Estable'
         end
$$;

-- Si un punto está a 500 m o menos del de la estación (haversine, radio medio de la Tierra). Solo se calcula
-- dentro de una caja de 0,01° (más de 1 km en todo el Perú): sin la caja, una latitud 360° más allá daría lo
-- mismo. Sin coordenadas, no.
create or replace function privado.relevo_ana_cerca(lat double precision, lon double precision,
                                                    lat_estacion double precision, lon_estacion double precision)
returns boolean
language sql
immutable
parallel safe
as $$
  select case when pg_catalog.abs(lat - lat_estacion) < 0.01 and pg_catalog.abs(lon - lon_estacion) < 0.01
              then 2 * 6371008.8 * pg_catalog.asin(least(1, pg_catalog.sqrt(greatest(0,
                     pg_catalog.power(pg_catalog.sin(pg_catalog.radians(lat - lat_estacion) / 2), 2)
                     + pg_catalog.cos(pg_catalog.radians(lat_estacion)) * pg_catalog.cos(pg_catalog.radians(lat))
                       * pg_catalog.power(pg_catalog.sin(pg_catalog.radians(lon - lon_estacion) / 2), 2)))))
                   <= 500
              else false end
$$;

-- Si la lectura de esa fecha y hora ('HH:MM') ya pasó a la hora p_ahora, todo en hora de Perú, sin holgura.
-- Una hora mal escrita, no. La hora se arma con make_time y no con ::time (que acepta 'now' y por eso no es
-- inmutable: Postgres no pondría la función dentro de la consulta).
create or replace function privado.relevo_ana_ya_paso(p_fecha date, p_hora text, p_ahora timestamp)
returns boolean
language sql
immutable
parallel safe
as $$
  select case when p_hora ~ '^([01][0-9]|2[0-3]):[0-5][0-9]$'
              then p_fecha + pg_catalog.make_time(pg_catalog.substr(p_hora, 1, 2)::int,
                                                  pg_catalog.substr(p_hora, 4, 2)::int, 0) <= p_ahora
              else false end
$$;

-- Un rechazo de la RPC: deja la marca de su minuto y motivo en relevo_ana_rechazo (sin nada de la llamada;
-- si ya está, no escribe nada: una avalancha de rechazos no escribe una fila por llamada) y da la respuesta
-- {"ok": false, "motivo": m}.
create or replace function privado.relevo_ana_rechazar(p_motivo text)
returns jsonb
language plpgsql
set search_path = ''
as $$
begin
  insert into privado.relevo_ana_rechazo (minuto, motivo) values (date_trunc('minute', now()), p_motivo)
  on conflict (minuto, motivo) do nothing;
  return jsonb_build_object('ok', false, 'motivo', p_motivo);
end $$;

create or replace function public.relevo_ana(p_fecha date, p_filas jsonb, p_version text default null)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_ahora   timestamp := now() at time zone 'America/Lima';   -- hora de Perú
  v_hoy     date := (now() at time zone 'America/Lima')::date;
  v_pais      text;
  v_ip        inet;
  v_ip_texto  text;
  v_red_texto text;
  v_sal       bytea;
  v_origen    int;
  v_red       int;
  v_con_ayer  boolean := false;
  v_filas     int;
  v_validas   jsonb;
  v_propias   jsonb;
  v_vistas    jsonb;
  v_votos     int;
  v_calzan    int;
  v_ilegibles int;
  v_de_la_red bigint;
  v_motivo    text;
  v_nuevos    int := 0;
  v_bytes     bigint;
  v_envios    bigint;
begin
  -- 1. Solo desde el Perú. cf-ipcountry y cf-connecting-ip los pone Cloudflare; sin ellas, o si no se
  --    pueden leer, la llamada cuenta como de afuera.
  begin
    select h ->> 'cf-ipcountry', (h ->> 'cf-connecting-ip')::inet
      into v_pais, v_ip
      from (select nullif(current_setting('request.headers', true), '')::jsonb as h) c;
  exception when data_exception then
    v_pais := null;
  end;
  if v_pais is distinct from 'PE' or v_ip is null then
    return privado.relevo_ana_rechazar('fuera_del_peru');
  end if;
  -- una IPv4 escrita como IPv6 (::ffff:a.b.c.d) es esa IPv4
  if family(v_ip) = 6 and v_ip << inet '::ffff:0.0.0.0/96' then
    v_ip := inet '0.0.0.0' + (v_ip - inet '::ffff:0.0.0.0');
  end if;

  -- 2. El reporte de hoy o el de ayer (fechas de Perú).
  if p_fecha is null or p_fecha not in (v_hoy, v_hoy - 1) then
    return privado.relevo_ana_rechazar('fecha');
  end if;

  -- 3. Forma y tamaño.
  if jsonb_typeof(p_filas) is distinct from 'array' then
    return privado.relevo_ana_rechazar('formato');
  end if;
  v_filas := jsonb_array_length(p_filas);
  if v_filas > 200 or pg_column_size(p_filas) > 100 * 1024 then
    return privado.relevo_ana_rechazar('tamano');
  end if;
  if exists (select 1 from jsonb_array_elements(p_filas) as f (fila)
              where not coalesce(jsonb_typeof(f.fila) = 'object' and f.fila ? 'ESTACION' and f.fila ? 'VALOR'
                                 and privado.relevo_ana_texto(f.fila ->> 'HORA') ~ '^([01][0-9]|2[0-3]):[0-5][0-9]$',
                                 false)) then
    return privado.relevo_ana_rechazar('formato');
  end if;

  -- 4. El origen y su red, con la sal de la fecha del reporte (se crea con el primer envío de esa fecha: el
  --    mismo teléfono es el mismo origen para el reporte de una fecha, lo mande cuando lo mande). La IP no se
  --    guarda.
  insert into privado.relevo_sal (fecha, sal) values (p_fecha, extensions.gen_random_bytes(32))
  on conflict (fecha) do nothing;
  select s.sal into v_sal from privado.relevo_sal s where s.fecha = p_fecha;
  if v_sal is null then
    raise exception 'relevo_ana: falta la sal (privado.relevo_sal)';
  end if;
  v_ip_texto := case family(v_ip) when 4 then host(v_ip) else network(set_masklen(v_ip, 64))::text end;
  v_red_texto := network(set_masklen(v_ip, case family(v_ip) when 4 then 24 else 48 end))::text;
  v_origen := ('x' || left(encode(extensions.hmac(convert_to(v_ip_texto, 'UTF8'), v_sal, 'sha256'), 'hex'), 2))
              ::bit(8)::int;
  v_red := ('x' || left(encode(extensions.hmac(convert_to(v_red_texto, 'UTF8'), v_sal, 'sha256'), 'hex'), 4))
           ::bit(16)::int;
  -- un reporte de hoy vacío: si la misma red (con la sal de ayer) mandó el de ayer con filas que calzaron en
  -- las 2 h anteriores, para que el worker lo cuente. La red de ayer no se guarda
  if p_fecha = v_hoy and v_filas = 0 then
    select exists (select 1 from privado.relevo_sal s
                    join privado.relevo_ana_envio e
                      on e.fecha = s.fecha
                     and e.red = ('x' || left(encode(extensions.hmac(convert_to(v_red_texto, 'UTF8'), s.sal, 'sha256'),
                                                     'hex'), 4))::bit(16)::int
                   where s.fecha = v_hoy - 1 and e.filas > e.descartadas
                     and e.recibido > now() - interval '120 minutes')
      into v_con_ayer;
  end if;

  -- 5. Límites del origen y de su red, de la misma fecha de reporte, en serie por red; y el techo de envíos.
  perform pg_advisory_xact_lock(hashtextextended('relevo_ana:' || p_fecha || ':' || v_red, 0));
  if (select count(*) from privado.relevo_ana_envio e
       where e.red = v_red and e.origen = v_origen and e.fecha = p_fecha
         and e.recibido > now() - interval '1 hour') >= 6 then
    return privado.relevo_ana_rechazar('limite');
  end if;
  if (select count(*) from privado.relevo_ana_envio e
       where e.red = v_red and e.fecha = p_fecha and e.recibido > now() - interval '1 hour') >= 60 then
    return privado.relevo_ana_rechazar('limite_red');
  end if;
  select c.envios into v_envios from privado.relevo_ana_cuenta c where c.id = 1;
  if v_envios is null then
    raise exception 'relevo_ana: falta la cuenta de envíos (privado.relevo_ana_cuenta)';
  end if;
  if v_envios >= 200000 then
    return privado.relevo_ana_rechazar('lleno');
  end if;

  -- 6. Lo que llegó de cada estación conocida, todavía sin el candado de todos: de cada estación, la fila de
  --    hora más nueva (entre iguales, la primera). Calza si tiene el mismo nombre y río, está a 500 m o menos,
  --    trae los mismos umbrales leídos como número y el valor legible, y su hora ya pasó. De lo que calza: lo
  --    que este origen ya votó a esa hora solo se anota como visto otra vez (propia); es un voto nuevo si su
  --    red ya votó esa hora con el mismo valor, o si es una hora nueva para su red y ni este origen sumó otra
  --    hora de esa estación en la hora de reloj en curso ni su red tres; lo demás (otro valor para una hora que
  --    su red ya votó, una hora nueva de más) y lo que no calza, con su hora ya pasada, queda como visto.
  with recibidas as (
    select f.n,
           privado.relevo_ana_texto(f.fila ->> 'ESTACION') as estacion,
           coalesce(privado.relevo_ana_texto(f.fila ->> 'RIO'), '') as rio,
           privado.relevo_ana_texto(f.fila ->> 'HORA') as hora,
           f.fila ->> 'VALOR' as valor,
           f.fila ->> 'UALERTA' as umbral_alerta,
           f.fila ->> 'UEMERGENCIA' as umbral_emergencia,
           f.fila ->> 'TENDENCIA' as tendencia,
           f.fila ->> 'LATITUD' as lat,
           f.fila ->> 'LONGITUD' as lon
    from jsonb_array_elements(p_filas) with ordinality as f (fila, n)
  ), unicas as (
    select distinct on (r.estacion, r.rio) r.*
    from recibidas r
    order by r.estacion, r.rio, r.hora desc, r.n
  ), revisadas as (
    select u.estacion, u.rio, u.hora,
           privado.relevo_ana_num(u.valor) as valor,
           privado.relevo_ana_tendencia(u.tendencia) as tendencia,
           privado.relevo_ana_legible(u.valor) and privado.relevo_ana_legible(u.umbral_alerta)
             and privado.relevo_ana_legible(u.umbral_emergencia)
             and privado.relevo_ana_cerca(privado.relevo_ana_num(u.lat), privado.relevo_ana_num(u.lon), e.lat, e.lon)
             as legible,
           privado.relevo_ana_ya_paso(p_fecha, u.hora, v_ahora) as paso,
           privado.relevo_ana_num(u.umbral_alerta) is not distinct from e.umbral_alerta
             and privado.relevo_ana_num(u.umbral_emergencia) is not distinct from e.umbral_emergencia as mismo_umbral
    from unicas u
    join privado.ana_estacion e on e.estacion = u.estacion and e.rio = u.rio
  ), con_su_red as (
    select r.*,
           r.legible and r.paso and r.mismo_umbral as calza,
           exists (select 1 from privado.relevo_ana_voto v
                    where v.fecha = p_fecha and v.estacion = r.estacion and v.rio = r.rio and v.hora = r.hora
                      and v.red = v_red and v.origen = v_origen) as propia,
           -- null: su red no votó esa hora
           (select bool_and(v.valor is not distinct from r.valor and v.tendencia is not distinct from r.tendencia)
              from privado.relevo_ana_voto v
             where v.fecha = p_fecha and v.estacion = r.estacion and v.rio = r.rio and v.hora = r.hora
               and v.red = v_red) as como_su_red,
           exists (select 1 from privado.relevo_ana_voto v
                    where v.fecha = p_fecha and v.estacion = r.estacion and v.rio = r.rio and v.red = v_red
                      and v.origen = v_origen and v.hora <> r.hora and v.recibido >= date_trunc('hour', now()))
             as origen_con_otra,
           (select count(*) from (select 1 from privado.relevo_ana_voto v
                                   where v.fecha = p_fecha and v.estacion = r.estacion and v.rio = r.rio
                                     and v.red = v_red and v.hora <> r.hora
                                   group by v.hora having min(v.recibido) >= date_trunc('hour', now())) h)
             as horas_de_la_red
    from revisadas r
  ), decididas as (
    -- vota nunca es null: una fila que no fuera voto ni visto se perdería (y la red que la vio contaría como
    -- que no la vio)
    select c.*,
           c.calza and c.propia as refresca,
           c.calza and not c.propia
             and coalesce(c.como_su_red, not c.origen_con_otra and c.horas_de_la_red < 3) as vota
    from con_su_red c
  ), umbral as (
    insert into privado.relevo_ana_umbral (hora, fecha, estacion, rio, red)
    select date_trunc('hour', now()), p_fecha, d.estacion, d.rio, v_red
    from decididas d
    where d.legible and d.paso and not d.mismo_umbral
      and (select count(*) from privado.relevo_ana_umbral m
            where m.hora = date_trunc('hour', now()) and m.fecha = p_fecha and m.estacion = d.estacion
              and m.rio = d.rio) < 2
    on conflict (hora, fecha, estacion, rio, red) do nothing
  )
  select coalesce(jsonb_agg(jsonb_build_object('estacion', d.estacion, 'rio', d.rio, 'hora', d.hora,
                                               'valor', d.valor, 'tendencia', d.tendencia))
                    filter (where d.vota), '[]'::jsonb),
         coalesce(jsonb_agg(jsonb_build_object('estacion', d.estacion, 'rio', d.rio, 'hora', d.hora))
                    filter (where d.refresca), '[]'::jsonb),
         coalesce(jsonb_agg(jsonb_build_object('estacion', d.estacion, 'rio', d.rio, 'hora', d.hora))
                    filter (where d.paso and not d.refresca and not d.vota), '[]'::jsonb),
         count(*) filter (where d.vota),
         count(*) filter (where d.calza),
         count(*) filter (where not (d.legible and d.paso))
    into v_validas, v_propias, v_vistas, v_votos, v_calzan, v_ilegibles
    from decididas d;
  -- las filas de estaciones conocidas que no se pueden leer (un número ilegible, lejos de su estación o de una
  -- hora que todavía no llega): una marca. Otros umbrales, otro valor o una hora de más no son un problema de
  -- SIFEC (las de estaciones que SIFEC no conoce, tampoco: un reporte real trae muchas)
  if v_ilegibles > 0 then
    perform privado.relevo_ana_rechazar('fila');
  end if;

  -- 7. Lo que este origen ya había votado no cambia: solo se anota que lo volvió a ver como la lectura más
  --    nueva de su estación (visto; el worker lo usa para ver si una lectura más nueva quedó sin respaldo).
  --    No agrega votos: no gasta los límites de votos nuevos ni espera el candado de todos.
  update privado.relevo_ana_voto v set visto = now()
    from jsonb_to_recordset(v_propias) as x (estacion text, rio text, hora text)
   where v.fecha = p_fecha and v.estacion = x.estacion and v.rio = x.rio and v.hora = x.hora
     and v.red = v_red and v.origen = v_origen;

  -- 8. Solo si hay votos nuevos: 2 000 votos nuevos por hora por red y, en serie para todos, 40 000 por hora
  --    entre todos, salvo los primeros 500 de cada red, y el techo de 32 MiB de votos y vistos ('lleno'); si no
  --    dejan, sus filas quedan como vistas (con el techo, tampoco: no cabe nada) y el envío se guarda igual.
  --    Lleno, el envío cuenta en lo que mandó su red y, sin sus votos, contradice lo más nuevo (disputa y "sin
  --    datos"); el worker decide como si la pasada no respondiera hasta que la purga lo baje del techo.
  if v_votos > 0 then
    select coalesce(sum(e.votos_nuevos), 0) into v_de_la_red from privado.relevo_ana_envio e
     where e.red = v_red and e.fecha = p_fecha and e.recibido > now() - interval '1 hour';
    if v_de_la_red >= 2000 then
      v_motivo := 'limite_red';
    else
      perform pg_advisory_xact_lock(hashtextextended('relevo_ana', 0));
      if v_de_la_red >= 500 and (select coalesce(sum(e.votos_nuevos), 0) from privado.relevo_ana_envio e
                                  where e.recibido > now() - interval '1 hour') >= 40000 then
        v_motivo := 'limite_global';
      end if;
    end if;
    if v_motivo is null then
      select c.bytes into v_bytes from privado.relevo_ana_cuenta c where c.id = 1;
      if v_bytes is null then
        raise exception 'relevo_ana: falta la cuenta de votos (privado.relevo_ana_cuenta)';
      end if;
      if v_bytes >= 32 * 1024 * 1024 then
        v_motivo := 'lleno';
      end if;
    end if;
    if v_motivo is null then
      with nuevos as (
        insert into privado.relevo_ana_voto (fecha, estacion, rio, hora, origen, red, valor, tendencia)
        select p_fecha, x.estacion, x.rio, x.hora, v_origen, v_red, x.valor, x.tendencia
        from jsonb_to_recordset(v_validas) as x (estacion text, rio text, hora text, valor double precision,
                                                 tendencia text)
        on conflict (fecha, estacion, rio, hora, red, origen) do nothing
        returning 1
      )
      select count(*) into v_nuevos from nuevos;
    else
      v_vistas := v_vistas || v_validas;
    end if;
  end if;

  -- Lo visto, si cabe (con el techo de 32 MiB no entra nada nuevo): de cada estación, la hora más nueva que
  -- mandó este origen sin que fuera voto, y cuándo. En serie por red (el candado de su red).
  if jsonb_array_length(v_vistas) > 0
     and (select c.bytes from privado.relevo_ana_cuenta c where c.id = 1) < 32 * 1024 * 1024 then
    with llegadas as (
      select x.estacion, x.rio, x.hora from jsonb_to_recordset(v_vistas) as x (estacion text, rio text, hora text)
    ), ya_vistas as (
      update privado.relevo_ana_vista s set hora = greatest(s.hora, l.hora), visto = now()
        from llegadas l
       where s.fecha = p_fecha and s.estacion = l.estacion and s.rio = l.rio and s.red = v_red
         and s.origen = v_origen
      returning s.estacion, s.rio
    )
    insert into privado.relevo_ana_vista (fecha, estacion, rio, red, origen, hora)
    select p_fecha, l.estacion, l.rio, v_red, v_origen, l.hora
    from llegadas l
    where not exists (select 1 from ya_vistas y where y.estacion = l.estacion and y.rio = l.rio)
    on conflict (fecha, estacion, rio, red, origen) do nothing;
  end if;

  -- 9. El envío cuenta aunque no deje votos nuevos (para los límites); para decir que una red mandó el
  --    reporte de una fecha, el worker solo cuenta los envíos con filas que calzaron (o un "[]" de hoy de una
  --    red que también mandó el de ayer: con_ayer).
  insert into privado.relevo_ana_envio (fecha, origen, red, con_ayer, version, filas, votos_nuevos, descartadas)
  values (p_fecha, v_origen, v_red, v_con_ayer, left(privado.relevo_ana_texto(p_version), 20), v_filas, v_nuevos,
          v_filas - v_calzan);

  if v_motivo is not null then
    return privado.relevo_ana_rechazar(v_motivo);
  end if;
  if v_nuevos > 0 then
    return jsonb_build_object('ok', true, 'nuevos', v_nuevos);
  end if;
  return jsonb_build_object('ok', true, 'repetido', true);
end $$;

-- Seguridad: las tablas del relevo, con RLS sin políticas y sin permisos fuera del dueño (el worker se conecta
-- como postgres, el dueño); las funciones de ayuda y el trigger, solo el dueño; la RPC, anon y authenticated.
-- El Data API no expone el esquema privado.
alter table privado.relevo_sal enable row level security;
alter table privado.ana_estacion enable row level security;
alter table privado.relevo_ana_envio enable row level security;
alter table privado.relevo_ana_voto enable row level security;
alter table privado.relevo_ana_vista enable row level security;
alter table privado.relevo_ana_rechazo enable row level security;
alter table privado.relevo_ana_umbral enable row level security;
alter table privado.relevo_ana_cuenta enable row level security;
revoke all on privado.relevo_sal, privado.ana_estacion, privado.relevo_ana_envio, privado.relevo_ana_voto,
  privado.relevo_ana_vista, privado.relevo_ana_rechazo, privado.relevo_ana_umbral, privado.relevo_ana_cuenta
  from public, anon, authenticated;
revoke all on function privado.relevo_ana_contar() from public, anon, authenticated;
revoke all on function privado.relevo_ana_texto(text) from public, anon, authenticated;
revoke all on function privado.relevo_ana_num(text) from public, anon, authenticated;
revoke all on function privado.relevo_ana_legible(text) from public, anon, authenticated;
revoke all on function privado.relevo_ana_tendencia(text) from public, anon, authenticated;
revoke all on function privado.relevo_ana_cerca(double precision, double precision, double precision,
                                                double precision) from public, anon, authenticated;
revoke all on function privado.relevo_ana_ya_paso(date, text, timestamp) from public, anon, authenticated;
revoke all on function privado.relevo_ana_rechazar(text) from public, anon, authenticated;
revoke all on function public.relevo_ana(date, jsonb, text) from public, anon, authenticated;
grant execute on function public.relevo_ana(date, jsonb, text) to anon, authenticated;

comment on column public.lectura_caudal.origen is
  'De dónde vino la lectura: ''comunidad'' si la escribió el relevo comunitario de ANA (la confirmaron teléfonos '
  'con la app SIFEC); null si vino de ANA directo (la ingesta o el relevo ''ana'') o es de antes de esta columna.';
comment on table privado.relevo_sal is
  'Sales de los hashes de origen y de red del relevo comunitario de ANA: una por fecha de reporte (32 bytes al '
  'azar), creada con el primer envío de esa fecha. Solo la lee el dueño; el worker borra las de antes de ayer.';
comment on table privado.ana_estacion is
  'Estaciones de ANA que SIFEC conoce (estacion y rio como en lectura_caudal), con coordenadas, umbrales, '
  'departamento, provincia y unidad. La RPC relevo_ana solo guarda votos de filas que calzan con una (a 500 m o '
  'menos y con los mismos umbrales). Sembrada con la última lectura de cada estación de lectura_caudal; la '
  'mantiene el worker.';
comment on table privado.relevo_ana_envio is
  'Envíos aceptados por la RPC relevo_ana, aunque no dejen votos nuevos: límites por origen, por red y global, y '
  'qué redes mandaron cada fecha. origen y red son 8 y 16 bits de un HMAC con la sal de la fecha: la IP no se '
  'guarda. con_ayer: un "[]" de hoy de una red que también mandó el de ayer. Los purga el worker.';
comment on table privado.relevo_ana_voto is
  'Votos del relevo comunitario de ANA: lo que un teléfono con la app SIFEC leyó de ANA, una fila por lectura '
  '(fecha, estacion, rio, hora), red y origen, con su valor y su tendencia (una red, un solo valor por lectura). '
  'Los escribe solo la RPC relevo_ana; el worker pasa a lectura_caudal las lecturas que confirman dos redes sin '
  'otras dos en contra, y los purga.';
comment on table privado.relevo_ana_vista is
  'Lo que llegó a la RPC relevo_ana de una estación conocida sin ser un voto (una hora nueva de más, otro valor '
  'para una hora que su red ya votó, una fila que no calza o votos que no entraron por un límite): de cada fecha, '
  'estación, red y origen, la hora más nueva que mandó así y la última vez. El worker no cuenta en contra de una '
  'lectura a quien la vio, y los purga.';
comment on table privado.relevo_ana_rechazo is
  'Marcas de los rechazos de la RPC relevo_ana: una por minuto y motivo (''fila'': filas de estaciones conocidas '
  'que no se pudieron usar), sin contar cuántos. Sin la IP ni el origen. El worker las resume en el log y las '
  'purga a los 2 días.';
comment on table privado.relevo_ana_umbral is
  'Estaciones conocidas que llegaron a la RPC relevo_ana con otros umbrales: una marca por hora, fecha, estación y '
  'red, a lo más 2 por hora, fecha y estación. Si las mandan dos redes o más, el worker deja la estación sin dato '
  'y avisa hasta revisarla; las purga a los 2 días.';
comment on table privado.relevo_ana_cuenta is
  'Cuántos votos, bytes de votos y vistos y envíos hay en relevo_ana_voto, relevo_ana_vista y relevo_ana_envio '
  '(una fila), para los techos de 32 MiB y 200 000 envíos de la RPC relevo_ana. La llevan los triggers '
  'relevo_ana_voto_contar_*, relevo_ana_vista_contar_* y relevo_ana_envio_contar_*.';
comment on function public.relevo_ana(date, jsonb, text) is
  'Relevo comunitario de ANA: la app SIFEC manda el reporte de caudales de ANA de una fecha (hoy o ayer, Perú) tal '
  'como lo leyó. Solo desde el Perú (cf-ipcountry de Cloudflare); 6 envíos por hora por origen y 60 por red, 2 000 '
  'votos nuevos por hora por red y 40 000 entre todos (salvo los primeros 500 de cada red), un valor por lectura y '
  'red, una hora nueva por estación y origen en cada hora (tres por red), y techos de 32 MiB y 200 000 envíos; '
  'guarda un voto por fila que calza con una estación conocida y lo demás como visto. Responde {ok, nuevos}, '
  '{ok, repetido} u {ok: false, motivo}; un rechazo nunca es un error. La IP no se guarda. El contrato con la app: '
  '1. La app lee el reporte de ANA de hoy y lo manda mientras está abierta y en pantalla: al abrir y después cada '
  'hora (no antes de 50 min desde su último envío de esa fecha), aunque no haya cambiado y aunque el servidor ya '
  'tenga datos al día por los teléfonos. Solo deja de leer para el relevo si ANA directo (el latido ''ana'') está al '
  'día: un latido ''ana'' sin fuente ''comunidad'' y sin fallas, o uno ''ingesta'', con caudal y de los últimos 90 '
  'min (lo que hace saltar a la tarea ana_comunidad). 2. Antes del de hoy manda el de ayer si el de hoy viene vacío '
  '("[]") o si no mandó el de ayer en las últimas 6 h. 3. Como mucho 6 envíos por hora por teléfono, con p_version = '
  'la versión de la app. Un rechazo no se reintenta en esa hora. 4. Con la app cerrada no manda nada (un relevo en '
  'segundo plano es una decisión abierta).';
