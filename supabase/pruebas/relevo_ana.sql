-- Prueba de la migración supabase/migrations/20261222220000_relevo_ana_comunidad.sql (relevo comunitario
-- de ANA) en un Postgres vacío y sin red. En una base nueva crea lo mínimo que en Supabase ya existe (los
-- roles anon, authenticated y service_role con los permisos por defecto del esquema public, el esquema
-- extensions con pgcrypto, el esquema privado, la tabla latido, lectura_caudal con sus columnas y la vista
-- caudal_actual de schema.sql, y alerta solo con lo que usa el worker; sin PostGIS, geom es un point y
-- ST_MakePoint y ST_SetSRID son de mentira),
-- aplica la migración TAL CUAL (antes, una prueba en seco que se deshace; al final, otra vez: es
-- idempotente) y llama a la RPC relevo_ana como lo hace PostgREST: con el rol anon (o authenticated) y las
-- cabeceras de Cloudflare en request.headers, puestas con set_config(..., true) solo para esa llamada. Las
-- filas que se envían son copias reales de los reportes de ANA del 21 y del 22-12-2026, con solo las
-- claves que manda la app.
--
-- Comprueba la siembra de privado.ana_estacion (con departamento, provincia y unidad), la columna origen
-- de lectura_caudal y caudal_actual, las funciones de ayuda (textos, números, tendencia, distancia y hora,
-- sin holgura) y que Postgres las pone dentro de la consulta, cada rechazo (fuera del Perú o sin cabecera,
-- fecha vieja o futura, formato, tamaño, límites de envíos por origen y por red, y los techos de bytes y de
-- envíos) y que cada uno deja una sola marca por minuto y motivo en privado.relevo_ana_rechazo (también en
-- una avalancha), que con los límites de votos nuevos por red y entre todos (salvo los primeros 500 de cada
-- red) el envío se guarda igual, sin votos nuevos y con sus filas como vistas, que con el techo de bytes
-- (lleno) el envío se guarda igual, sin votos nuevos ni vistos y con lo ya votado anotado como visto otra vez,
-- y que esos envíos cuentan en contra de lo más nuevo (SQL_FORMAS), que la sal de cada fecha la
-- crea su primer envío, el voto aceptado y el repetido (que solo anota visto), el origen y la red (8 y 16
-- bits del HMAC con la sal de su fecha) y con_ayer de un "[]" de hoy, que no se guarda una estación
-- desconocida ni una con coordenadas, umbrales o números distintos o ilegibles ni una hora que todavía no
-- llega, que las de otros umbrales quedan marcadas por hora, estación y red en privado.relevo_ana_umbral (a
-- lo más 2 por hora, fecha y estación) y que la marca 'fila' es solo de lo que no se puede leer, que un envío
-- deja un solo voto por estación, que una red vota un solo valor por lectura y cada origen suma a lo más una
-- hora nueva por estación en cada hora de reloj (su red, tres), que lo demás queda como visto en
-- privado.relevo_ana_vista (la hora más nueva), que la IP no queda en ninguna columna ni en ningún texto, que
-- anon y authenticated no pueden leer ni escribir las tablas nuevas, que la cuenta de votos, bytes (de votos
-- y vistos) y envíos sigue a las tablas, las sentencias del worker (backend/ingesta/relevo_comunidad.py y
-- guardar.py) sobre esas tablas, lectura_caudal y alerta (SQL_FORMAS solo con los 8 orígenes más recientes de
-- cada fecha y red, y también con un buzón grande y cientos de orígenes por red, dentro de su tope), y que la
-- segunda aplicación no cambia nada (ni las sales). Las sentencias del worker van en
-- bloques "-- sql: módulo.NOMBRE" seguidos de un prepare: son las mismas del código con %s cambiado por $1,
-- $2... (backend/tests/test_relevo_ana_bd.py lo revisa). Probado que la RPC crea las sales, las de ayer y
-- hoy se cambian por unas fijas: con 8 bits, dos orígenes de una red chocan 1 vez de cada 256, y la prueba
-- no depende del azar.
--
-- Cómo correrla, desde la raíz del repo (en Git Bash: MSYS_NO_PATHCONV=1 delante de cada docker y
-- "$(pwd -W)" en lugar de "$PWD"):
--   docker run -d --rm --name relevo_prueba --network none --memory 400m -e POSTGRES_PASSWORD=prueba \
--     -v "$PWD/supabase:/supabase:ro" postgres:16-alpine
--   until docker exec relevo_prueba pg_isready -q -U postgres -h 127.0.0.1; do sleep 1; done
--   docker exec relevo_prueba psql -U postgres -X -q -v ON_ERROR_STOP=1 -f /supabase/pruebas/relevo_ana.sql
--   docker stop relevo_prueba
-- Cada corrida empieza de cero en la base relevo_ana_prueba (la borra y la vuelve a crear). Si todo pasa,
-- termina con "relevo_ana: N comprobaciones, todas bien". Si una falla, psql corta ahí con "FALLA: ..." y
-- sale con código 3. Tarda unos segundos (el buzón grande, algunos más); si se corre a minuto y medio de la
-- medianoche de Lima, primero espera a que pase. Las llamadas con una hora de hoy recién pasada o que todavía no llega se omiten en los
-- primeros y en los últimos minutos del día de Lima (la regla igual se prueba con horas fijas en
-- relevo_ana_ya_paso).

\set ON_ERROR_STOP 1
set client_min_messages = warning;

-- ===========================================================================
-- Una base nueva (los roles son de todo el servidor: se crean una sola vez)
-- ===========================================================================
\c postgres
set client_min_messages = warning;
drop database if exists relevo_ana_prueba with (force);
create database relevo_ana_prueba;
\c relevo_ana_prueba
set client_min_messages = warning;
-- los resultados de las consultas no se muestran: solo los \echo y los errores
\o /dev/null
-- a punto de la medianoche de Lima, "hoy" cambiaría a media prueba (la RPC acepta hoy y ayer): se espera
select (now() at time zone 'America/Lima')::time >= time '23:58:30' as cerca_de_medianoche \gset
\if :cerca_de_medianoche
\echo 'esperando la medianoche de Lima: hoy cambiaría a media prueba'
select pg_sleep(extract(epoch from date_trunc('day', now() at time zone 'America/Lima') + interval '1 day 2 seconds'
                                   - now() at time zone 'America/Lima'));
\endif

-- ===========================================================================
-- Lo que en Supabase ya existe
-- ===========================================================================
do $$
begin
  if not exists (select from pg_roles where rolname = 'anon') then
    create role anon nologin;
  end if;
  if not exists (select from pg_roles where rolname = 'authenticated') then
    create role authenticated nologin;
  end if;
  if not exists (select from pg_roles where rolname = 'service_role') then
    create role service_role nologin bypassrls;
  end if;
  if not exists (select from pg_roles where rolname = 'otro') then
    create role otro nologin;                 -- un rol cualquiera: no debe poder llamar la RPC
  end if;
end $$;
-- Supabase da todo en el esquema public a anon, authenticated y service_role (también las funciones nuevas)
grant usage on schema public to anon, authenticated, service_role;
alter default privileges in schema public grant all on tables to anon, authenticated, service_role;
alter default privileges in schema public grant all on functions to anon, authenticated, service_role;
alter default privileges in schema public grant all on sequences to anon, authenticated, service_role;
create schema extensions;
create extension pgcrypto with schema extensions;
create schema privado;
revoke all on schema privado from public, anon, authenticated;

-- Sin PostGIS: geom es un point (x = longitud, y = latitud) y estas dos funciones hacen lo que el worker usa.
create function public.st_makepoint(x double precision, y double precision) returns point
language sql immutable as $$ select point(x, y) $$;
create function public.st_setsrid(p point, srid integer) returns point
language sql immutable as $$ select p $$;

-- lectura_caudal como en schema.sql (lat y lon, generadas desde geom) y caudal_actual tal cual.
create table public.lectura_caudal (
  id                bigint generated always as identity primary key,
  estacion          text not null,
  rio               text,
  departamento      text,
  provincia         text,
  fecha             date not null,
  hora              text not null,
  valor             double precision,
  unidad            text,
  umbral_alerta     double precision,
  umbral_emergencia double precision,
  tendencia         text,
  estado            text,
  geom              point,
  lat               double precision generated always as (geom[1]) stored,
  lon               double precision generated always as (geom[0]) stored,
  ts_captura        timestamptz not null default now(),
  unique (estacion, rio, fecha, hora)
);
create view public.caudal_actual with (security_invoker = true) as
select distinct on (estacion, rio)
  estacion, rio, departamento, provincia, fecha, hora, valor, unidad,
  umbral_alerta, umbral_emergencia, tendencia, estado, lat, lon, ts_captura
from public.lectura_caudal
where fecha >= (now() at time zone 'America/Lima')::date - 1
order by estacion, rio, fecha desc, hora desc;
create table public.latido (
  servicio text primary key,
  ts       timestamptz not null default now(),
  resumen  jsonb
);
-- alerta, solo con lo que usa el worker del relevo (las demás columnas de schema.sql no hacen falta aquí).
create table public.alerta (
  id         bigint generated always as identity primary key,
  tipo       text,
  referencia text,
  nivel      text,
  detalle    text,
  ts         timestamptz default now()
);

-- Estaciones conocidas, copiadas de lectura_caudal (estación, río, departamento, provincia, unidad,
-- coordenadas, umbrales y fecha de su última lectura; la copia no trae la hora). Amaru Mayu está dos veces:
-- desde diciembre su río viene con espacios duros (U+00A0) y en septiembre venía sin ellos. Santa Ana es
-- homónima en dos ríos.
insert into public.lectura_caudal (estacion, rio, departamento, provincia, unidad, fecha, hora, umbral_alerta,
                                   umbral_emergencia, geom) values
  ('Palmales', 'Zarumilla', 'Tumbes', 'Zarumilla', 'm³/s', '2026-12-18', '23:00', 600, 800,
   point(-80.187063, -3.652913)),
  ('El Tigre', 'Tumbes', 'Tumbes', 'Tumbes', 'm³/s', '2026-12-18', '23:00', 700, 1000, point(-80.4568, -3.7688)),
  ('Biavo', 'Biavo', 'San Martin', 'Bellavista', 'm', '2026-12-18', '23:00', null, null, point(-76.4777, -7.2549)),
  ('Bellavista', 'Napo', 'Loreto', 'Maynas', 'm.s.n.m', '2026-12-18', '23:00', 86.92, 85.81, point(-73.073, -3.482)),
  ('Santa Ana', 'Corpacancha', 'Junin', 'Yauli', 'm³/s', '2026-12-18', '23:00', null, null,
   point(-76.186558, -11.357646)),
  ('Santa Ana', 'Santa Ana', 'Junin', 'Yauli', 'm³/s', '2026-12-01', '23:00', null, null,
   point(-76.186558, -11.357646)),
  ('Enapu Perú', 'Itaya', 'Loreto', 'Maynas', 'm.s.n.m', '2026-12-18', '23:00', 116.5, 117,
   point(-73.23694, -3.72722)),
  ('Amaru Mayu', 'Madre De Dios', 'Madre De Dios', 'Tambopata', 'm³/s', '2026-09-16', '23:00', 17000, 21000,
   point(-69.12456, -12.60033)),
  ('Amaru Mayu', E'Madre\u00a0De\u00a0Dios', 'Madre De Dios', 'Tambopata', 'm³/s', '2026-12-18', '23:00', 17000,
   21000, point(-69.12456, -12.60033));
-- Solo para probar la siembra (no son lecturas de ANA): una lectura vieja de Enapu Perú con los umbrales
-- de vaciante que tuvo desde agosto (108.78 / 107.97, ver backend/connectors/ana.py; manda la más nueva),
-- una estación sin río (la ingesta guarda '', pero la columna admite null) y una sin nombre (no se siembra).
insert into public.lectura_caudal (estacion, rio, departamento, provincia, unidad, fecha, hora, umbral_alerta,
                                   umbral_emergencia, geom) values
  ('Enapu Perú', 'Itaya', 'Loreto', 'Maynas', 'm.s.n.m', '2026-09-15', '23:00', 108.78, 107.97,
   point(-73.23694, -3.72722)),
  ('Estación de prueba sin río', null, 'Lima', 'Lima', 'm³/s', '2026-12-18', '23:00', 10, 20, point(-77.0, -12.0)),
  ('', 'Río de prueba sin estación', 'Lima', 'Lima', 'm³/s', '2026-12-18', '23:00', 10, 20, point(-77.0, -12.0));

-- ===========================================================================
-- Ayudas de la prueba (esquema prueba)
-- ===========================================================================
create schema prueba;
grant usage on schema prueba to anon, authenticated;
create table prueba.resultado (n bigint generated always as identity, nombre text not null);

-- Una comprobación: si no se cumple, la prueba corta ahí (ON_ERROR_STOP).
create function prueba.ok(p_nombre text, p_cumple boolean) returns void
language plpgsql security definer set search_path = '' as $$
begin
  if p_cumple is not true then
    raise exception 'FALLA: %', p_nombre;
  end if;
  insert into prueba.resultado (nombre) values (p_nombre);
end $$;

create function prueba.igual(p_nombre text, p_obtenido anycompatible, p_esperado anycompatible) returns void
language plpgsql security definer set search_path = '' as $$
begin
  if p_obtenido is distinct from p_esperado then
    raise exception 'FALLA: %: dio %, se esperaba %', p_nombre, p_obtenido, p_esperado;
  end if;
  insert into prueba.resultado (nombre) values (p_nombre);
end $$;

-- Hoy en el Perú (la fecha que la RPC compara con p_fecha).
create function prueba.hoy() returns date language sql stable as $$
  select (now() at time zone 'America/Lima')::date
$$;

-- Números fijos para cada texto, para los envíos, votos y vistos de relleno: de 16 bits para una red
-- (prueba.b) y de 8 para un origen (prueba.o).
create function prueba.b(p_texto text) returns int language sql immutable as $$
  select ('x' || left(encode(sha256(convert_to(p_texto, 'UTF8')), 'hex'), 4))::bit(16)::int
$$;
create function prueba.o(p_texto text) returns int language sql immutable as $$
  select ('x' || left(encode(sha256(convert_to(p_texto, 'UTF8')), 'hex'), 2))::bit(8)::int
$$;

-- Las cabeceras que PostgREST deja en request.headers: Cloudflare pone cf-ipcountry y cf-connecting-ip.
create function prueba.cab(p_pais text, p_ip text) returns text language sql immutable as $$
  select jsonb_strip_nulls(jsonb_build_object('cf-ipcountry', p_pais, 'cf-connecting-ip', p_ip,
                                              'x-forwarded-for', p_ip, 'user-agent', 'okhttp/4.12.0'))::text
$$;

-- Una llamada de la app: las cabeceras solo para esta transacción (como PostgREST), con el rol de la sesión.
create function prueba.llamar(p_cab text, p_fecha date, p_filas jsonb, p_version text default '2.3')
returns jsonb language plpgsql as $$
begin
  if p_cab is not null then
    perform set_config('request.headers', p_cab, true);
  end if;
  return public.relevo_ana(p_fecha, p_filas, p_version);
end $$;

-- Filas reales de los reportes de ANA (solo las claves que manda la app, con los espacios que trae ANA):
-- seis del 22-12-2026; la de Amaru Mayu, del 21-12-2026 (su río con espacios duros).
create table prueba.fila (nombre text primary key, fila jsonb not null);
insert into prueba.fila values
  ('palmales', '{"ESTACION": "Palmales", "RIO": "Zarumilla", "DEPARTAMENTO": "Tumbes", "PROVINCIA": "Zarumilla", "DISTRITO": "Matapalo", "OPERADOR": "PEBPT", "VALOR": "     61.85", "UNIDADMEDIDA": "m³/s", "UALERTA": "    600.00", "UEMERGENCIA": "    800.00", "TENDENCIA": "Descendente", "HORA": "08:00", "LATITUD": " -3.652913", "LONGITUD": "-80.187063", "IDESTACION": 6262}'),
  ('el_tigre', '{"ESTACION": "El Tigre", "RIO": "Tumbes", "DEPARTAMENTO": "Tumbes", "PROVINCIA": "Tumbes", "DISTRITO": "San Jacinto", "OPERADOR": "SENAMHI", "VALOR": "    192.14", "UNIDADMEDIDA": "m³/s", "UALERTA": "    700.00", "UEMERGENCIA": "   1000.00", "TENDENCIA": "Descendente", "HORA": "20:00", "LATITUD": " -3.768800", "LONGITUD": "-80.456800", "IDESTACION": 9630}'),
  ('biavo', '{"ESTACION": "Biavo", "RIO": "Biavo", "DEPARTAMENTO": "San Martin", "PROVINCIA": "Bellavista", "DISTRITO": "Alto Biavo", "OPERADOR": "SENAMHI", "VALOR": "      1.40", "UNIDADMEDIDA": "m", "UALERTA": "s.d.", "UEMERGENCIA": "s.d.", "TENDENCIA": "Ascendente", "HORA": "18:00", "LATITUD": " -7.254900", "LONGITUD": "-76.477700", "IDESTACION": 9524}'),
  ('bellavista', '{"ESTACION": "Bellavista", "RIO": "Napo", "DEPARTAMENTO": "Loreto", "PROVINCIA": "Maynas", "DISTRITO": "Mazan", "OPERADOR": "SENAMHI", "VALOR": "     89.01", "UNIDADMEDIDA": "m.s.n.m", "UALERTA": "     86.92", "UEMERGENCIA": "     85.81", "TENDENCIA": "Ascendente", "HORA": "06:00", "LATITUD": " -3.482000", "LONGITUD": "-73.073000", "IDESTACION": 9560}'),
  ('santa_ana', '{"ESTACION": "Santa Ana", "RIO": "Corpacancha", "DEPARTAMENTO": "Junin", "PROVINCIA": "Yauli", "DISTRITO": "Marcapomacocha", "OPERADOR": "ANA", "VALOR": "      0.25", "UNIDADMEDIDA": "m³/s", "UALERTA": "s.d.", "UEMERGENCIA": "s.d.", "TENDENCIA": "Descendente", "HORA": "19:00", "LATITUD": "-11.357646", "LONGITUD": "-76.186558", "IDESTACION": 6552}'),
  ('enapu', '{"ESTACION": "Enapu Perú", "RIO": "Itaya", "DEPARTAMENTO": "Loreto", "PROVINCIA": "Maynas", "DISTRITO": "Punchana", "OPERADOR": "SENAMHI", "VALOR": "    114.79", "UNIDADMEDIDA": "m.s.n.m", "UALERTA": "    116.50", "UEMERGENCIA": "    117.00", "TENDENCIA": "Ascendente", "HORA": "06:00", "LATITUD": " -3.727220", "LONGITUD": "-73.236940", "IDESTACION": 9656}'),
  ('amaru_mayu', '{"ESTACION": "Amaru Mayu", "RIO": "Madre\u00a0De\u00a0Dios", "DEPARTAMENTO": "Madre De Dios", "PROVINCIA": "Tambopata", "DISTRITO": "Las Piedras", "OPERADOR": "JIRAU", "VALOR": "   8702.39", "UNIDADMEDIDA": "m³/s", "UALERTA": "  17000.00", "UEMERGENCIA": "  21000.00", "TENDENCIA": "Ascendente", "HORA": "07:15", "LATITUD": "-12.600330", "LONGITUD": "-69.124560", "IDESTACION": 1881}');

create function prueba.f(p_nombre text) returns jsonb
language sql stable security definer set search_path = '' as $$
  select f.fila from prueba.fila f where f.nombre = p_nombre
$$;

-- p_filas con las filas nombradas, en ese orden.
create function prueba.filas(variadic p_nombres text[]) returns jsonb
language sql stable security definer set search_path = '' as $$
  select coalesce(jsonb_agg(f.fila order by n.i), '[]'::jsonb)
  from unnest(p_nombres) with ordinality as n (nombre, i)
  join prueba.fila f on f.nombre = n.nombre
$$;

-- Las siete filas reales juntas: lo que manda un teléfono (recortado a siete estaciones).
create function prueba.reporte() returns jsonb language sql stable as $$
  select prueba.filas('palmales', 'el_tigre', 'biavo', 'bellavista', 'santa_ana', 'enapu', 'amaru_mayu')
$$;

-- El plan de una consulta, en un solo texto (para ver si Postgres puso las funciones de ayuda adentro).
create function prueba.plan(p_consulta text) returns text language plpgsql as $$
declare
  r record;
  t text := '';
begin
  for r in execute 'explain (verbose, costs off) ' || p_consulta loop
    t := t || r."QUERY PLAN" || E'\n';
  end loop;
  return t;
end $$;

-- Lo que anon y authenticated no deben poder hacer con las tablas y funciones del esquema privado.
create function prueba.no_puede_nada() returns void language plpgsql as $$
declare
  s text;
begin
  foreach s in array array[
    'select * from privado.relevo_sal',
    'select * from privado.ana_estacion',
    'select * from privado.relevo_ana_envio',
    'select * from privado.relevo_ana_voto',
    'select * from privado.relevo_ana_vista',
    'select * from privado.relevo_ana_rechazo',
    'select * from privado.relevo_ana_umbral',
    'select * from privado.relevo_ana_cuenta',
    'insert into privado.relevo_ana_envio (fecha, origen, red, filas, votos_nuevos) '
      || 'values (current_date, 0, 0, 0, 0)',
    'insert into privado.relevo_ana_voto (fecha, estacion, rio, hora, origen, red) '
      || 'values (current_date, ''Palmales'', ''Zarumilla'', ''00:00'', 0, 0)',
    'insert into privado.relevo_ana_vista (fecha, estacion, rio, red, origen, hora) '
      || 'values (current_date, ''Palmales'', ''Zarumilla'', 0, 0, ''00:00'')',
    'insert into privado.ana_estacion (estacion, rio) values (''Inventada'', '''')',
    'insert into privado.relevo_ana_rechazo (minuto, motivo) values (now(), ''x'')',
    'insert into privado.relevo_ana_umbral (hora, fecha, estacion, rio, red) '
      || 'values (now(), current_date, ''Palmales'', ''Zarumilla'', 0)',
    'update privado.ana_estacion set umbral_alerta = 1',
    'update privado.relevo_sal set sal = sal',
    'update privado.relevo_ana_cuenta set votos = 0',
    'update privado.relevo_ana_cuenta set envios = 0',
    'update privado.relevo_ana_vista set visto = now()',
    'delete from privado.relevo_ana_voto',
    'delete from privado.relevo_ana_vista',
    'delete from privado.relevo_ana_envio',
    'delete from privado.relevo_ana_rechazo',
    'delete from privado.relevo_ana_umbral',
    'truncate privado.relevo_ana_voto',
    'truncate privado.relevo_ana_vista',
    'truncate privado.relevo_ana_envio',
    'select privado.relevo_ana_texto(''x'')',
    'select privado.relevo_ana_num(''1'')',
    'select privado.relevo_ana_legible(''1'')',
    'select privado.relevo_ana_tendencia(''Estable'')',
    'select privado.relevo_ana_cerca(0, 0, 0, 0)',
    'select privado.relevo_ana_ya_paso(current_date, ''00:00'', localtimestamp)',
    'select privado.relevo_ana_rechazar(''x'')'] loop
    begin
      execute s;
      raise exception 'FALLA: % pudo: %', current_user, s;
    exception when insufficient_privilege then
      null;
    end;
  end loop;
end $$;

-- Si lectura_caudal ya tiene la columna origen (la ingesta lo revisa antes de escribir): antes de la
-- migración, no.
-- sql: guardar.SQL_HAY_ORIGEN
prepare hay_origen as select exists (select 1 from pg_attribute where attrelid =
  to_regclass('public.lectura_caudal') and attname = 'origen' and not attisdropped);
create temp table r_hay_origen_antes (hay) as execute hay_origen;
select prueba.ok('SQL_HAY_ORIGEN: antes de la migración, lectura_caudal no tiene origen',
                 (select not bool_and(hay) from r_hay_origen_antes));

-- ===========================================================================
-- Prueba en seco: dentro de una transacción que se deshace, no deja nada
-- ===========================================================================
\echo '-- prueba en seco'
begin;
\ir ../migrations/20261222220000_relevo_ana_comunidad.sql
rollback;
select prueba.ok('la prueba en seco no deja nada',
                 to_regclass('privado.relevo_ana_voto') is null and to_regclass('privado.relevo_sal') is null
                 and to_regclass('privado.relevo_ana_vista') is null
                 and to_regclass('privado.ana_estacion') is null and to_regclass('privado.relevo_ana_cuenta') is null
                 and to_regclass('privado.relevo_ana_rechazo') is null
                 and to_regclass('privado.relevo_ana_umbral') is null
                 and to_regprocedure('public.relevo_ana(date, jsonb, text)') is null
                 and not exists (select 1 from pg_attribute where attrelid = 'public.lectura_caudal'::regclass
                                                             and attname = 'origen')
                 and (select count(*) from pg_attribute where attrelid = 'public.caudal_actual'::regclass
                                                          and attnum > 0) = 15);

-- ===========================================================================
-- La migración, en una transacción (como psql -1)
-- ===========================================================================
\echo '-- migración'
begin;
\ir ../migrations/20261222220000_relevo_ana_comunidad.sql
commit;

-- El origen de una IP como lo calcula la RPC (IPv4: la IP; IPv6: su /64) y la red (su /24 o /48), con la
-- sal de la fecha: los 8 primeros bits del HMAC-SHA256 (el origen) o los 16 primeros (la red).
create function prueba.origen(p_ip text, p_fecha date) returns int
language sql stable security definer set search_path = '' as $$
  select ('x' || left(encode(extensions.hmac(convert_to(p_ip, 'UTF8'), s.sal, 'sha256'), 'hex'), 2))::bit(8)::int
  from privado.relevo_sal s where s.fecha = p_fecha
$$;
create function prueba.red(p_red text, p_fecha date) returns int
language sql stable security definer set search_path = '' as $$
  select ('x' || left(encode(extensions.hmac(convert_to(p_red, 'UTF8'), s.sal, 'sha256'), 'hex'), 4))::bit(16)::int
  from privado.relevo_sal s where s.fecha = p_fecha
$$;
-- Quién mandó un envío, como lo ve la RPC, desde la IP del teléfono: su red y su origen juntos
-- (red * 256 + origen). Con 8 bits, teléfonos de redes distintas pueden tener el mismo origen: se busca
-- siempre por los dos.
create function prueba.de(p_ip text, p_fecha date) returns int
language sql stable security definer set search_path = '' as $$
  select prueba.red(network(set_masklen(i, case family(i) when 4 then 24 else 48 end))::text, p_fecha) * 256
         + prueba.origen(case family(i) when 4 then host(i) else network(set_masklen(i, 64))::text end, p_fecha)
  from (select p_ip::inet as i) x
$$;
-- Los bytes de los votos y de lo visto guardados, contados como la migración (72 por fila más sus textos).
create function prueba.bytes() returns bigint
language sql stable security definer set search_path = '' as $$
  select (select coalesce(sum(72 + octet_length(v.estacion) + octet_length(v.rio) + octet_length(v.hora)
                              + coalesce(octet_length(v.tendencia), 0)), 0)
            from privado.relevo_ana_voto v)
         + (select coalesce(sum(72 + octet_length(s.estacion) + octet_length(s.rio) + octet_length(s.hora)), 0)
              from privado.relevo_ana_vista s)
$$;
-- Cuántas marcas (una por minuto) lleva un motivo de rechazo.
create function prueba.rechazos(p_motivo text) returns bigint
language sql stable security definer set search_path = '' as $$
  select count(*) from privado.relevo_ana_rechazo r where r.motivo = p_motivo
$$;

create temp table r_hay_origen_despues (hay) as execute hay_origen;
select prueba.ok('SQL_HAY_ORIGEN: después de la migración, lectura_caudal tiene origen',
                 (select bool_and(hay) from r_hay_origen_despues));

select prueba.igual('ana_estacion: una fila por estación y río, sin la que no tiene nombre',
                    (select count(*) from privado.ana_estacion), 10::bigint);
select prueba.igual('ana_estacion: de cada estación, su última lectura',
                    (select array[umbral_alerta, umbral_emergencia] from privado.ana_estacion
                      where estacion = 'Enapu Perú'),
                    array[116.5, 117]::double precision[]);
select prueba.igual('ana_estacion: coordenadas, umbrales, departamento, provincia y unidad copiados',
                    (select row(rio, lat, lon, umbral_alerta, umbral_emergencia, departamento, provincia, unidad)::text
                       from privado.ana_estacion where estacion = 'Palmales'),
                    '(Zarumilla,-3.652913,-80.187063,600,800,Tumbes,Zarumilla,m³/s)');
select prueba.ok('ana_estacion: Amaru Mayu con sus dos ríos (con y sin espacios duros)',
                 (select count(*) = 2 and bool_or(rio = E'Madre\u00a0De\u00a0Dios') and bool_or(rio = 'Madre De Dios')
                    from privado.ana_estacion where estacion = 'Amaru Mayu'));
select prueba.ok('ana_estacion: sin umbrales quedan sin umbrales (Biavo)',
                 (select umbral_alerta is null and umbral_emergencia is null from privado.ana_estacion
                   where estacion = 'Biavo'));
select prueba.igual('ana_estacion: una estación sin río queda con río vacío',
                    (select rio from privado.ana_estacion where estacion = 'Estación de prueba sin río'), '');
select prueba.igual('relevo_sal: vacía hasta el primer envío de cada fecha', (select count(*) from privado.relevo_sal),
                    0::bigint);
select prueba.igual('relevo_ana_cuenta: una sola fila, en cero',
                    (select array_agg(array[votos, bytes, envios]) from privado.relevo_ana_cuenta),
                    array[[0, 0, 0]]::bigint[]);
select prueba.igual('lectura_caudal.origen: texto, nulo en las lecturas de antes',
                    (select format_type(atttypid, atttypmod) || ' ' || (select count(*) from public.lectura_caudal
                                                                        where origen is not null)
                       from pg_attribute where attrelid = 'public.lectura_caudal'::regclass and attname = 'origen'),
                    'text 0');
select prueba.igual('caudal_actual: las mismas columnas y origen al final',
                    (select string_agg(attname, ',' order by attnum) from pg_attribute
                      where attrelid = 'public.caudal_actual'::regclass and attnum > 0),
                    'estacion,rio,departamento,provincia,fecha,hora,valor,unidad,umbral_alerta,umbral_emergencia,'
                    'tendencia,estado,lat,lon,ts_captura,origen');
select prueba.ok('caudal_actual: sigue con security_invoker',
                 (select 'security_invoker=true' = any(reloptions) from pg_class
                   where oid = 'public.caudal_actual'::regclass));
select prueba.ok('RLS activada en las ocho tablas nuevas y sin políticas',
                 (select count(*) = 8 and bool_and(c.relrowsecurity) from pg_class c
                   where c.relnamespace = 'privado'::regnamespace
                     and c.relname in ('relevo_sal', 'ana_estacion', 'relevo_ana_envio', 'relevo_ana_voto',
                                       'relevo_ana_vista', 'relevo_ana_rechazo', 'relevo_ana_umbral',
                                       'relevo_ana_cuenta'))
                 and not exists (select 1 from pg_policy p join pg_class c on c.oid = p.polrelid
                                  where c.relnamespace = 'privado'::regnamespace));
select prueba.ok('las tablas nuevas no tienen columnas de tipo inet ni cidr',
                 not exists (select 1 from pg_attribute a join pg_class c on c.oid = a.attrelid
                              where c.relnamespace = 'privado'::regnamespace and a.attnum > 0
                                and a.atttypid in ('inet'::regtype, 'cidr'::regtype)));
select prueba.ok('relevo_ana: security definer y search_path vacío',
                 (select prosecdef and proconfig = array['search_path=""'] from pg_proc
                   where oid = 'public.relevo_ana(date, jsonb, text)'::regprocedure));
select prueba.ok('el trigger de la cuenta: security definer y search_path vacío; rechazar: search_path vacío',
                 (select prosecdef and proconfig = array['search_path=""'] from pg_proc
                   where oid = 'privado.relevo_ana_contar()'::regprocedure)
                 and (select not prosecdef and proconfig = array['search_path=""'] from pg_proc
                       where oid = 'privado.relevo_ana_rechazar(text)'::regprocedure));
select prueba.ok('las de una expresión: SQL, inmutables, sin search_path propio ni privilegios del dueño',
                 (select count(*) = 6 and bool_and(l.lanname = 'sql' and p.provolatile = 'i' and p.proconfig is null
                                                   and not p.prosecdef and not p.proisstrict)
                    from pg_proc p join pg_language l on l.oid = p.prolang
                   where p.pronamespace = 'privado'::regnamespace
                     and p.proname in ('relevo_ana_texto', 'relevo_ana_num', 'relevo_ana_legible',
                                       'relevo_ana_tendencia', 'relevo_ana_cerca', 'relevo_ana_ya_paso')));
select prueba.ok('Postgres pone las funciones de ayuda dentro de la consulta (no las llama fila por fila)',
                 (select bool_and(prueba.plan(c) !~ 'relevo_ana_' and prueba.plan(c) ~ q)
                    from (values ('select privado.relevo_ana_num(e.estacion) from privado.ana_estacion e', 'btrim'),
                                 ('select privado.relevo_ana_legible(e.rio) from privado.ana_estacion e', 'lower'),
                                 ('select privado.relevo_ana_tendencia(e.rio) from privado.ana_estacion e', 'lower'),
                                 ('select privado.relevo_ana_cerca(e.lat, e.lon, e.lat, e.lon) from privado.ana_estacion e',
                                  'asin'),
                                 ('select privado.relevo_ana_ya_paso(current_date, e.rio, localtimestamp) '
                                  'from privado.ana_estacion e', '~')) v (c, q)));
select prueba.ok('relevo_ana: la pueden llamar anon y authenticated; un rol cualquiera no',
                 has_function_privilege('anon', 'public.relevo_ana(date, jsonb, text)', 'execute')
                 and has_function_privilege('authenticated', 'public.relevo_ana(date, jsonb, text)', 'execute')
                 and not has_function_privilege('otro', 'public.relevo_ana(date, jsonb, text)', 'execute'));
select prueba.ok('relevo_ana no escribe avisos al registro (nada con la IP)',
                 (select prosrc !~* 'raise\s+(notice|log|info|warning|debug)' from pg_proc
                   where oid = 'public.relevo_ana(date, jsonb, text)'::regprocedure));
select prueba.ok('las funciones de ayuda y el trigger del esquema privado: solo el dueño',
                 not exists (select 1 from unnest(array['anon', 'authenticated', 'service_role', 'otro']) r,
                                           pg_proc p
                              where p.pronamespace = 'privado'::regnamespace and p.proname like 'relevo_ana_%'
                                and has_function_privilege(r, p.oid, 'execute'))
                 and (select count(*) = 8 from pg_proc p
                       where p.pronamespace = 'privado'::regnamespace and p.proname like 'relevo_ana_%'));
select prueba.ok('anon y authenticated: nada en el esquema privado ni en sus tablas ni en su secuencia',
                 not has_schema_privilege('anon', 'privado', 'usage')
                 and not has_schema_privilege('authenticated', 'privado', 'usage')
                 and not exists (select 1 from unnest(array['anon', 'authenticated', 'otro']) r,
                                               unnest(array['privado.relevo_sal', 'privado.ana_estacion',
                                                            'privado.relevo_ana_envio', 'privado.relevo_ana_voto',
                                                            'privado.relevo_ana_vista',
                                                            'privado.relevo_ana_rechazo',
                                                            'privado.relevo_ana_umbral',
                                                            'privado.relevo_ana_cuenta']) t
                                  where has_table_privilege(r, t, 'select, insert, update, delete, truncate, '
                                                                  'references, trigger'))
                 and not has_sequence_privilege('anon', 'privado.relevo_ana_envio_id_seq', 'usage, select, update')
                 and not has_sequence_privilege('authenticated', 'privado.relevo_ana_envio_id_seq',
                                                'usage, select, update'));
select prueba.igual('los triggers de la cuenta en las tablas de votos, vistos y envíos (insert, delete y truncate)',
                    (select string_agg(tgname, ', ' order by tgname) from pg_trigger
                      where tgrelid in ('privado.relevo_ana_voto'::regclass, 'privado.relevo_ana_vista'::regclass,
                                        'privado.relevo_ana_envio'::regclass)
                        and not tgisinternal),
                    'relevo_ana_envio_contar_borrados, relevo_ana_envio_contar_nuevos, relevo_ana_envio_contar_vaciado, '
                    'relevo_ana_vista_contar_borrados, relevo_ana_vista_contar_nuevos, relevo_ana_vista_contar_vaciado, '
                    'relevo_ana_voto_contar_borrados, relevo_ana_voto_contar_nuevos, relevo_ana_voto_contar_vaciado');
select prueba.igual('las columnas de lo visto: de cada fecha, estación, red y origen, la hora más nueva y cuándo',
                    (select string_agg(attname, ',' order by attnum) from pg_attribute
                      where attrelid = 'privado.relevo_ana_vista'::regclass and attnum > 0),
                    'fecha,estacion,rio,red,origen,hora,visto');
do $$
begin
  begin
    insert into privado.relevo_ana_envio (fecha, origen, red, filas, votos_nuevos)
    values (current_date, 256, 0, 0, 0);
    raise exception 'FALLA: entró un origen de más de 8 bits';
  exception when check_violation then
    null;
  end;
  begin
    insert into privado.relevo_ana_voto (fecha, estacion, rio, hora, origen, red)
    values (current_date, 'Palmales', 'Zarumilla', '00:00', 0, 65536);
    raise exception 'FALLA: entró una red de más de 16 bits';
  exception when check_violation then
    null;
  end;
  begin
    insert into privado.relevo_ana_vista (fecha, estacion, rio, red, origen, hora)
    values (current_date, 'Palmales', 'Zarumilla', 0, 256, '00:00');
    raise exception 'FALLA: entró un visto con un origen de más de 8 bits';
  exception when check_violation then
    null;
  end;
  begin
    insert into privado.relevo_ana_envio (fecha, origen, red, con_ayer, filas, votos_nuevos)
    values (current_date, 0, 0, null, 0, 0);
    raise exception 'FALLA: entró un envío sin con_ayer';
  exception when not_null_violation then
    null;
  end;
end $$;
select prueba.ok('origen y red: enteros de 8 y 16 bits; con_ayer, sí o no (las tablas no aceptan otra cosa)', true);

-- ===========================================================================
-- Funciones de ayuda (como dueño)
-- ===========================================================================
\echo '-- ayudas'
select prueba.igual('texto: sin espacios al borde (también tabulador, saltos de línea y espacio duro)',
                    privado.relevo_ana_texto(E' \t\n\r\f\u000b\u00a0Madre\u00a0De Dios\u00a0 \n'),
                    E'Madre\u00a0De Dios');
select prueba.ok('texto: vacío o null es null', privado.relevo_ana_texto(E'  \t\u00a0') is null
                                                and privado.relevo_ana_texto(null) is null);
select prueba.igual('texto: otros espacios de Unicode no se quitan', privado.relevo_ana_texto(E'\u2003600'), E'\u2003600');
select prueba.igual('número: los de ANA',
                    array[privado.relevo_ana_num('    600.00'), privado.relevo_ana_num(' -3.652913'),
                          privado.relevo_ana_num('  17000.00'), privado.relevo_ana_num('8e2'),
                          privado.relevo_ana_num('.5'), privado.relevo_ana_num('+1.'), privado.relevo_ana_num('1E-05')],
                    array[600, -3.652913, 17000, 800, 0.5, 1, 0.00001]::double precision[]);
select prueba.ok('número: lo que no tiene la forma de un decimal es null',
                 (select bool_and(privado.relevo_ana_num(t) is null)
                    from unnest(array['s.d.', '', '600 m', '6_00', 'nan', 'inf', '-Infinity', '1e100', '0x10',
                                      E'\u0666\u0660\u0660', E'\u2003600', '1.2.3', '--1', repeat('1', 41),
                                      null]) t));
select prueba.ok('legible: vacío, las marcas de "sin dato" de ana._num o un número',
                 (select bool_and(privado.relevo_ana_legible(t))
                    from unnest(array['', '   ', 's.d.', 'S.D.', 'sd', 'n.d.', 'ND', 'null', ' 600.00 ', '-3.65',
                                      null]) t));
select prueba.ok('legible: lo que Python podría leer distinto, no',
                 (select bool_and(not privado.relevo_ana_legible(t))
                    from unnest(array['6_00', 'nan', 'NaN', 'inf', '+Infinity', '1e100', E'\u0666\u0660\u0660',
                                      E'\u2003600', '600 m', 'abc', 's.d', repeat('9', 41)]) t));
select prueba.igual('tendencia: las tres de ANA, sin importar mayúsculas ni espacios; otra cosa, null',
                    array[privado.relevo_ana_tendencia(' ascendente '), privado.relevo_ana_tendencia('DESCENDENTE'),
                          privado.relevo_ana_tendencia(E'Estable\u00a0'), privado.relevo_ana_tendencia('Sube, evacuen'),
                          privado.relevo_ana_tendencia(''), privado.relevo_ana_tendencia(null)],
                    array['Ascendente', 'Descendente', 'Estable', null, null, null]);
select prueba.ok('cerca: el mismo punto y a 489 m (0,0044°) sí; a 511 m (0,0046°) no',
                 privado.relevo_ana_cerca(-3.652913, -80.187063, -3.652913, -80.187063)
                 and privado.relevo_ana_cerca(-3.652913 - 0.0044, -80.187063, -3.652913, -80.187063)
                 and not privado.relevo_ana_cerca(-3.652913 - 0.0046, -80.187063, -3.652913, -80.187063)
                 and privado.relevo_ana_cerca(-12.60033, -69.12456 + 0.0045, -12.60033, -69.12456)
                 and not privado.relevo_ana_cerca(-12.60033, -69.12456 + 0.0047, -12.60033, -69.12456));
select prueba.ok('cerca: 360° más allá (el mismo seno) o sin coordenadas, no',
                 not privado.relevo_ana_cerca(-3.652913 + 360, -80.187063, -3.652913, -80.187063)
                 and not privado.relevo_ana_cerca(-3.652913, -80.187063 - 360, -3.652913, -80.187063)
                 and not privado.relevo_ana_cerca(null, -80.187063, -3.652913, -80.187063)
                 and not privado.relevo_ana_cerca(-3.652913, -80.187063, null, null));
select prueba.ok('ya pasó: la misma hora o antes sí; un minuto después no (sin holgura)',
                 privado.relevo_ana_ya_paso(date '2026-12-22', '08:00', timestamp '2026-12-22 08:00')
                 and not privado.relevo_ana_ya_paso(date '2026-12-22', '08:01', timestamp '2026-12-22 08:00')
                 and not privado.relevo_ana_ya_paso(date '2026-12-22', '08:30', timestamp '2026-12-22 08:00')
                 and privado.relevo_ana_ya_paso(date '2026-12-21', '23:59', timestamp '2026-12-22 00:00')
                 and not privado.relevo_ana_ya_paso(date '2026-12-22', '23:59', timestamp '2026-12-22 23:58'));
select prueba.ok('ya pasó: una hora mal escrita, no',
                 not privado.relevo_ana_ya_paso(date '2026-12-21', '24:00', timestamp '2026-12-22 12:00')
                 and not privado.relevo_ana_ya_paso(date '2026-12-21', '8:00', timestamp '2026-12-22 12:00')
                 and coalesce(privado.relevo_ana_ya_paso(date '2026-12-21', null, timestamp '2026-12-22 12:00'),
                              false) is false);

-- ===========================================================================
-- Rechazos: ninguno es un error, ninguno deja un envío ni un voto, y cada uno deja la marca de su minuto
-- ===========================================================================
\echo '-- rechazos'
set role anon;
select prueba.ok('esta sesión todavía no tiene request.headers', current_setting('request.headers', true) is null);
select prueba.igual('sin cabeceras', public.relevo_ana(prueba.hoy() - 1, prueba.filas('palmales'), '2.3'),
                    '{"ok": false, "motivo": "fuera_del_peru"}');
select prueba.igual('cabeceras vacías', prueba.llamar('', prueba.hoy() - 1, prueba.filas('palmales')),
                    '{"ok": false, "motivo": "fuera_del_peru"}');
select prueba.igual('sin las cabeceras de Cloudflare',
                    prueba.llamar('{"user-agent": "okhttp/4.12.0"}', prueba.hoy() - 1, prueba.filas('palmales')),
                    '{"ok": false, "motivo": "fuera_del_peru"}');
select prueba.igual('cabeceras que no son JSON', prueba.llamar('no es json', prueba.hoy() - 1, prueba.filas('palmales')),
                    '{"ok": false, "motivo": "fuera_del_peru"}');
select prueba.igual('cabeceras que son una lista', prueba.llamar('["PE"]', prueba.hoy() - 1, prueba.filas('palmales')),
                    '{"ok": false, "motivo": "fuera_del_peru"}');
select prueba.igual('desde otro país',
                    prueba.llamar(prueba.cab('US', '203.0.113.99'), prueba.hoy() - 1, prueba.filas('palmales')),
                    '{"ok": false, "motivo": "fuera_del_peru"}');
select prueba.igual('país desconocido para Cloudflare (XX)',
                    prueba.llamar(prueba.cab('XX', '203.0.113.99'), prueba.hoy() - 1, prueba.filas('palmales')),
                    '{"ok": false, "motivo": "fuera_del_peru"}');
select prueba.igual('red Tor (T1)',
                    prueba.llamar(prueba.cab('T1', '203.0.113.99'), prueba.hoy() - 1, prueba.filas('palmales')),
                    '{"ok": false, "motivo": "fuera_del_peru"}');
select prueba.igual('país en minúsculas (Cloudflare lo manda en mayúsculas)',
                    prueba.llamar(prueba.cab('pe', '203.0.113.99'), prueba.hoy() - 1, prueba.filas('palmales')),
                    '{"ok": false, "motivo": "fuera_del_peru"}');
select prueba.igual('del Perú, pero sin la IP',
                    prueba.llamar(prueba.cab('PE', null), prueba.hoy() - 1, prueba.filas('palmales')),
                    '{"ok": false, "motivo": "fuera_del_peru"}');
select prueba.igual('del Perú, con una IP ilegible',
                    prueba.llamar(prueba.cab('PE', 'no-es-una-ip'), prueba.hoy() - 1, prueba.filas('palmales')),
                    '{"ok": false, "motivo": "fuera_del_peru"}');
select prueba.igual('del Perú, con la IP como número de JSON',
                    prueba.llamar('{"cf-ipcountry": "PE", "cf-connecting-ip": 3221226000}', prueba.hoy() - 1,
                                  prueba.filas('palmales')),
                    '{"ok": false, "motivo": "fuera_del_peru"}');
select prueba.igual('con IP, pero sin país',
                    prueba.llamar(prueba.cab(null, '192.0.2.10'), prueba.hoy() - 1, prueba.filas('palmales')),
                    '{"ok": false, "motivo": "fuera_del_peru"}');

select prueba.igual('fecha de antes de ayer',
                    prueba.llamar(prueba.cab('PE', '192.0.2.10'), prueba.hoy() - 2, prueba.filas('palmales')),
                    '{"ok": false, "motivo": "fecha"}');
select prueba.igual('fecha de mañana',
                    prueba.llamar(prueba.cab('PE', '192.0.2.10'), prueba.hoy() + 1, prueba.filas('palmales')),
                    '{"ok": false, "motivo": "fecha"}');
select prueba.igual('fecha de hace un año',
                    prueba.llamar(prueba.cab('PE', '192.0.2.10'), prueba.hoy() - 365, prueba.filas('palmales')),
                    '{"ok": false, "motivo": "fecha"}');
select prueba.igual('sin fecha', prueba.llamar(prueba.cab('PE', '192.0.2.10'), null, prueba.filas('palmales')),
                    '{"ok": false, "motivo": "fecha"}');

select prueba.igual('p_filas es un objeto',
                    prueba.llamar(prueba.cab('PE', '192.0.2.10'), prueba.hoy() - 1, prueba.f('palmales')),
                    '{"ok": false, "motivo": "formato"}');
select prueba.igual('p_filas es un texto',
                    prueba.llamar(prueba.cab('PE', '192.0.2.10'), prueba.hoy() - 1, '"Palmales"'),
                    '{"ok": false, "motivo": "formato"}');
select prueba.igual('sin p_filas', prueba.llamar(prueba.cab('PE', '192.0.2.10'), prueba.hoy() - 1, null),
                    '{"ok": false, "motivo": "formato"}');
select prueba.igual('p_filas es null de JSON',
                    prueba.llamar(prueba.cab('PE', '192.0.2.10'), prueba.hoy() - 1, 'null'),
                    '{"ok": false, "motivo": "formato"}');
select prueba.igual('una fila que no es un objeto',
                    prueba.llamar(prueba.cab('PE', '192.0.2.10'), prueba.hoy() - 1, '[1]'),
                    '{"ok": false, "motivo": "formato"}');
select prueba.igual('una fila que es un texto con el nombre de una clave',
                    prueba.llamar(prueba.cab('PE', '192.0.2.10'), prueba.hoy() - 1, '["ESTACION"]'),
                    '{"ok": false, "motivo": "formato"}');
select prueba.igual('una fila que es una lista',
                    prueba.llamar(prueba.cab('PE', '192.0.2.10'), prueba.hoy() - 1, '[["ESTACION", "VALOR", "HORA"]]'),
                    '{"ok": false, "motivo": "formato"}');
select prueba.igual('una fila sin ESTACION',
                    prueba.llamar(prueba.cab('PE', '192.0.2.10'), prueba.hoy() - 1,
                                  jsonb_build_array(prueba.f('palmales') - 'ESTACION')),
                    '{"ok": false, "motivo": "formato"}');
select prueba.igual('una fila sin VALOR',
                    prueba.llamar(prueba.cab('PE', '192.0.2.10'), prueba.hoy() - 1,
                                  jsonb_build_array(prueba.f('palmales') - 'VALOR')),
                    '{"ok": false, "motivo": "formato"}');
select prueba.igual('una fila sin HORA',
                    prueba.llamar(prueba.cab('PE', '192.0.2.10'), prueba.hoy() - 1,
                                  jsonb_build_array(prueba.f('palmales') - 'HORA')),
                    '{"ok": false, "motivo": "formato"}');
select prueba.ok('una HORA mal escrita: 7:00, 24:00, 12:60, 08:00:00, 8 am, 1200 (número), null o 08 00',
                 (select count(*) = 8 and bool_and(prueba.llamar(prueba.cab('PE', '192.0.2.10'), prueba.hoy() - 1,
                                                                 jsonb_build_array(prueba.f('palmales')
                                                                                   || jsonb_build_object('HORA', h::jsonb)))
                                                   = '{"ok": false, "motivo": "formato"}')
                    from unnest(array['"7:00"', '"24:00"', '"12:60"', '"08:00:00"', '"8 am"', '1200', 'null',
                                      '"08 00"']) h));
select prueba.igual('una fila mala entre filas buenas: se rechaza el envío entero',
                    prueba.llamar(prueba.cab('PE', '192.0.2.10'), prueba.hoy() - 1,
                                  prueba.filas('palmales', 'el_tigre')
                                  || jsonb_build_array(prueba.f('biavo') || '{"HORA": "6 am"}')),
                    '{"ok": false, "motivo": "formato"}');

select prueba.igual('más de 200 filas',
                    prueba.llamar(prueba.cab('PE', '192.0.2.10'), prueba.hoy() - 1,
                                  (select jsonb_agg(prueba.f('palmales')) from generate_series(1, 201))),
                    '{"ok": false, "motivo": "tamano"}');
select prueba.igual('más de 100 kB',
                    prueba.llamar(prueba.cab('PE', '192.0.2.10'), prueba.hoy() - 1,
                                  jsonb_build_array(prueba.f('palmales')
                                                    || jsonb_build_object('DEPARTAMENTO', repeat('x', 110000)))),
                    '{"ok": false, "motivo": "tamano"}');
select prueba.ok('una avalancha de rechazos (500 llamadas de afuera en la misma transacción) no escribe una fila '
                 'por llamada',
                 (select count(*) = 500 from generate_series(1, 500) i
                   where prueba.llamar(prueba.cab('US', '203.0.113.' || (i % 250)), prueba.hoy(), '[]')
                         = '{"ok": false, "motivo": "fuera_del_peru"}'));
reset role;
select prueba.igual('ningún rechazo deja un envío, un voto ni una sal',
                    (select count(*) from privado.relevo_ana_envio) + (select count(*) from privado.relevo_ana_voto)
                    + (select count(*) from privado.relevo_sal),
                    0::bigint);
select prueba.ok('cada rechazo deja una marca por minuto y motivo, sin nada de la llamada (hubo 513 rechazos)',
                 (select bool_and(prueba.rechazos(m) between 1 and 2)
                    from unnest(array['fuera_del_peru', 'fecha', 'formato', 'tamano']) m)
                 and (select count(*) from privado.relevo_ana_rechazo) <= 8);
select prueba.ok('las marcas: el minuto en punto y el motivo, nada más',
                 (select bool_and(minuto = date_trunc('minute', minuto)) from privado.relevo_ana_rechazo)
                 and (select string_agg(attname, ',' order by attnum) from pg_attribute
                       where attrelid = 'privado.relevo_ana_rechazo'::regclass and attnum > 0) = 'minuto,motivo');

-- ===========================================================================
-- Votos aceptados y repetidos; orígenes y redes
-- ===========================================================================
\echo '-- votos'
-- La sal de cada fecha la crea el primer envío de esa fecha (32 bytes al azar). Probado eso, se cambian por
-- unas fijas: con 8 bits, dos orígenes de una red chocan 1 vez de cada 256 y la prueba no debe depender del
-- azar (los dos envíos de prueba se borran).
set role anon;
select prueba.igual('el primer envío de ayer',
                    prueba.llamar(prueba.cab('PE', '198.51.100.250'), prueba.hoy() - 1, '[]'),
                    '{"ok": true, "repetido": true}');
select prueba.igual('el primer envío de hoy',
                    prueba.llamar(prueba.cab('PE', '198.51.100.250'), prueba.hoy(), '[]'),
                    '{"ok": true, "repetido": true}');
reset role;
select prueba.ok('el primer envío de cada fecha crea su sal: una por fecha, de 32 bytes, distintas',
                 (select count(*) = 2 and count(distinct sal) = 2 and bool_and(octet_length(sal) = 32)
                         and bool_and(fecha in (prueba.hoy() - 1, prueba.hoy()))
                    from privado.relevo_sal));
delete from privado.relevo_ana_envio;
update privado.relevo_sal set sal = sha256(convert_to('sal fija de la prueba ' || (fecha - prueba.hoy()), 'UTF8'));
select prueba.ok('con las sales fijas, cada teléfono de la prueba es otro origen u otra red, y cada red, otra',
                 (select count(distinct (d, k)) = count(*) and count(distinct (d, k / 256)) = count(distinct (d, red))
                    from (select d, prueba.de(ip, prueba.hoy() + d) as k,
                                 network(set_masklen(ip::inet, case family(ip::inet) when 4 then 24 else 48 end)) as red
                            from (values (-1, '192.0.2.10'), (-1, '192.0.2.11'), (-1, '192.0.2.99'),
                                         (-1, '2001:db8:1:2::10'), (-1, '2001:db8:1:3::10'), (-1, '198.51.100.7'),
                                         (-1, '198.51.100.77'), (-1, '198.51.100.50'), (-1, '198.51.100.20'),
                                         (-1, '198.51.100.88'), (-1, '203.0.113.5'), (-1, '203.0.113.12'),
                                         (-1, '203.0.113.13'), (-1, '203.0.113.8'), (-1, '203.0.113.10'),
                                         (-1, '203.0.113.20'), (-1, '203.0.113.21'), (-1, '2001:db8:a:1::1'),
                                         (-1, '2001:db8:a:2::1'), (-1, '2001:db8:a:3::1'), (-1, '2001:db8:a:4::1'),
                                         (-1, '2001:db8:a:5::1'), (-1, '2001:db8:b:1::1'), (-1, '2001:db8:5:1::1'),
                                         (-1, '2001:db8:5:2::1'), (-1, '2001:db8:6:1::1'), (-1, '2001:db8:7:2::1'),
                                         (-1, '2001:db8:7:3::1'), (-1, '2001:db8:8:1::1'), (-1, '2001:db8:c:1::1'),
                                         (-1, '2001:db8:9:1::1'), (-1, '2001:db8:9:3::1'), (-1, '2001:db8:e:1::1'),
                                         (-1, '2001:db8:f:1::1'), (-1, '2001:db8:10:1::1'), (-1, '2001:db8:11:1::1'),
                                         (-1, '198.18.0.70'), (-1, '198.19.0.70'), (0, '192.0.2.10'),
                                         (0, '203.0.113.6'), (0, '198.51.100.20'), (0, '198.51.100.21'),
                                         (0, '2001:db8:d:1::1')) v (d, ip)) x));
set role anon;
select prueba.igual('las siete filas reales: siete votos nuevos',
                    prueba.llamar(prueba.cab('PE', '192.0.2.10'), prueba.hoy() - 1, prueba.reporte()),
                    '{"ok": true, "nuevos": 7}');
reset role;
update privado.relevo_ana_voto set recibido = recibido - interval '1 hour', visto = visto - interval '1 hour';
set role anon;
select prueba.igual('el mismo envío otra vez: repetido',
                    prueba.llamar(prueba.cab('PE', '192.0.2.10'), prueba.hoy() - 1, prueba.reporte()),
                    '{"ok": true, "repetido": true}');
reset role;
select prueba.ok('el repetido solo anota que lo volvió a ver como lo más nuevo (visto), no cambia recibido',
                 (select count(*) = 7 and bool_and(visto > now() - interval '1 minute')
                         and bool_and(recibido < visto - interval '50 minutes')
                    from privado.relevo_ana_voto));
set role anon;
select prueba.igual('otro origen de la misma red: siete votos nuevos',
                    prueba.llamar(prueba.cab('PE', '192.0.2.11'), prueba.hoy() - 1, prueba.reporte()),
                    '{"ok": true, "nuevos": 7}');
select prueba.igual('una IPv6: siete votos nuevos',
                    prueba.llamar(prueba.cab('PE', '2001:db8:1:2::10'), prueba.hoy() - 1, prueba.reporte()),
                    '{"ok": true, "nuevos": 7}');
select prueba.igual('otra IPv6 del mismo /64: el mismo origen, repetido',
                    prueba.llamar(prueba.cab('PE', '2001:db8:1:2:ffff::20'), prueba.hoy() - 1, prueba.reporte()),
                    '{"ok": true, "repetido": true}');
select prueba.igual('una IPv6 de otro /64 del mismo /48: siete votos nuevos',
                    prueba.llamar(prueba.cab('PE', '2001:db8:1:3::10'), prueba.hoy() - 1, prueba.reporte()),
                    '{"ok": true, "nuevos": 7}');
select prueba.igual('una IPv4 escrita como IPv6: el mismo origen, repetido',
                    prueba.llamar(prueba.cab('PE', '::ffff:192.0.2.10'), prueba.hoy() - 1, prueba.reporte()),
                    '{"ok": true, "repetido": true}');
set role authenticated;
select prueba.igual('con sesión (authenticated) también',
                    prueba.llamar(prueba.cab('PE', '198.51.100.7'), prueba.hoy() - 1, prueba.filas('palmales')),
                    '{"ok": true, "nuevos": 1}');
reset role;

select prueba.igual('votos guardados', (select count(*) from privado.relevo_ana_voto), 29::bigint);
select prueba.igual('envíos guardados, también los repetidos', (select count(*) from privado.relevo_ana_envio), 8::bigint);
select prueba.igual('orígenes distintos (cada uno, en su red)',
                    (select count(distinct (red, origen)) from privado.relevo_ana_envio), 5::bigint);
select prueba.igual('redes distintas (dos /24 y un /48)', (select count(distinct red) from privado.relevo_ana_envio),
                    3::bigint);
select prueba.ok('origen y red de una IPv4: los 8 y 16 primeros bits del HMAC de la IP y de su /24 con la sal',
                 exists (select 1 from privado.relevo_ana_envio e
                          where e.origen = prueba.origen('192.0.2.10', prueba.hoy() - 1)
                            and e.red = prueba.red('192.0.2.0/24', prueba.hoy() - 1))
                 and (select bool_and(origen between 0 and 255 and red between 0 and 65535)
                        from privado.relevo_ana_envio));
select prueba.ok('origen y red de una IPv6: el HMAC de su /64 y de su /48 con la sal',
                 exists (select 1 from privado.relevo_ana_envio e
                          where e.origen = prueba.origen('2001:db8:1:2::/64', prueba.hoy() - 1)
                            and e.red = prueba.red('2001:db8:1::/48', prueba.hoy() - 1)));
select prueba.ok('dos orígenes de la misma red: la misma red en sus votos',
                 (select count(*) = 14 and count(distinct origen) = 2 from privado.relevo_ana_voto
                   where red = prueba.red('192.0.2.0/24', prueba.hoy() - 1)));
select prueba.ok('con la sal: el origen no es el hash de la IP sin sal',
                 prueba.origen('192.0.2.10', prueba.hoy() - 1)
                 not in (('x' || left(encode(sha256(convert_to('192.0.2.10', 'UTF8')), 'hex'), 2))::bit(8)::int,
                         ('x' || left(encode(extensions.hmac('192.0.2.10', '', 'sha256'), 'hex'), 2))::bit(8)::int));
select prueba.igual('el primer envío: filas, votos nuevos, descartadas, versión, fecha y con_ayer (solo de un "[]" de hoy)',
                    (select row(filas, votos_nuevos, descartadas, version, fecha = prueba.hoy() - 1, con_ayer)::text
                       from privado.relevo_ana_envio order by id limit 1),
                    '(7,7,0,2.3,t,f)');
select prueba.igual('el envío repetido: ningún voto nuevo',
                    (select row(filas, votos_nuevos, descartadas)::text from privado.relevo_ana_envio
                      order by id offset 1 limit 1),
                    '(7,0,0)');
select prueba.igual('un voto: solo el valor como número, la tendencia y la hora',
                    (select row(v.hora, v.valor, v.tendencia)::text from privado.relevo_ana_voto v
                      where v.estacion = 'Palmales' and v.red * 256 + v.origen = prueba.de('192.0.2.10', prueba.hoy() - 1)),
                    '(08:00,61.85,Descendente)');
select prueba.igual('las columnas de un voto: nada de lo que manda el teléfono sobre la estación',
                    (select string_agg(attname, ',' order by attnum) from pg_attribute
                      where attrelid = 'privado.relevo_ana_voto'::regclass and attnum > 0),
                    'fecha,estacion,rio,hora,origen,red,valor,tendencia,recibido,visto');
select prueba.igual('Biavo, sin umbrales (s.d.), calza con la estación sin umbrales',
                    (select string_agg(distinct valor::text, ',') || ' x' || count(*)
                       from privado.relevo_ana_voto where estacion = 'Biavo'),
                    '1.4 x4');
select prueba.ok('Amaru Mayu: con el río que conoce SIFEC (con sus espacios duros)',
                 (select count(*) = 4 and bool_and(rio = E'Madre\u00a0De\u00a0Dios') from privado.relevo_ana_voto
                   where estacion = 'Amaru Mayu'));
select prueba.ok('cada voto: con la fecha que mandó la app',
                 (select bool_and(fecha = prueba.hoy() - 1) from privado.relevo_ana_voto));

-- el reporte de hoy: otra sal, y el mismo teléfono es otro origen (no se puede seguir de un día a otro)
set role anon;
select prueba.igual('hoy a las 00:00 (ya pasó): un voto nuevo',
                    prueba.llamar(prueba.cab('PE', '192.0.2.10'), prueba.hoy(),
                                  jsonb_build_array(prueba.f('palmales') || '{"HORA": "00:00"}')),
                    '{"ok": true, "nuevos": 1}');
reset role;
select prueba.ok('una sal por fecha: dos sales distintas',
                 (select count(*) = 2 and count(distinct sal) = 2 from privado.relevo_sal));
select prueba.ok('el mismo teléfono con otra fecha: otro origen y otra red',
                 prueba.origen('192.0.2.10', prueba.hoy()) <> prueba.origen('192.0.2.10', prueba.hoy() - 1)
                 and prueba.red('192.0.2.0/24', prueba.hoy()) <> prueba.red('192.0.2.0/24', prueba.hoy() - 1)
                 and exists (select 1 from privado.relevo_ana_voto
                              where fecha = prueba.hoy() and red * 256 + origen = prueba.de('192.0.2.10', prueba.hoy())));

-- ===========================================================================
-- Estaciones desconocidas o distintas; números ilegibles; valores vacíos
-- ===========================================================================
\echo '-- estaciones'
select now() as t_estaciones \gset
set role anon;
select prueba.igual('solo se guardan las filas que calzan con una estación conocida y se leen sin dudas',
                    prueba.llamar(prueba.cab('PE', '203.0.113.5'), prueba.hoy() - 1, jsonb_build_array(
                      prueba.f('palmales') || '{"ESTACION": "Estación inventada"}',     -- desconocida
                      prueba.f('el_tigre') || '{"RIO": "Zarumilla"}',                   -- conocida, en otro río
                      prueba.f('biavo') || '{"LATITUD": "-7.260900"}',                  -- a 667 m (0,006°)
                      prueba.f('bellavista') || '{"UALERTA": "86.93"}',                 -- otro umbral de alerta
                      prueba.f('enapu') || '{"UEMERGENCIA": "s.d."}',                   -- sin el umbral que SIFEC conoce
                      prueba.f('santa_ana') || '{"LATITUD": "-11.360346"}',             -- se guarda: a 300 m (0,0027°)
                      prueba.f('amaru_mayu')                                            -- se guarda: espacios al borde
                        || '{"ESTACION": "  Amaru Mayu ", "RIO": "\tMadre\u00a0De\u00a0Dios\u00a0"}',
                      prueba.f('palmales') || '{"UALERTA": "600", "UEMERGENCIA": "8e2"}')),  -- se guarda: mismos números
                    '{"ok": true, "nuevos": 3}');
select prueba.igual('coordenadas o números que no se leen sin dudas: nada se guarda',
                    prueba.llamar(prueba.cab('PE', '203.0.113.12'), prueba.hoy() - 1, jsonb_build_array(
                      prueba.f('el_tigre') || '{"LATITUD": "356.231200"}',              -- 360° más allá: el mismo seno
                      prueba.f('palmales') || '{"LONGITUD": "-80.187063x"}',            -- coordenada ilegible
                      prueba.f('bellavista') || '{"LATITUD": "s.d."}',                  -- sin coordenadas
                      prueba.f('biavo') || '{"UALERTA": "nan"}',                        -- Python lee nan donde no hay umbral
                      prueba.f('enapu') || '{"VALOR": "1e999"}',                        -- Python lee infinito
                      prueba.f('santa_ana') || '{"UEMERGENCIA": "x"}',                  -- texto donde no hay umbral
                      prueba.f('amaru_mayu') || '{"VALOR": "\u0668\u0667\u0660\u0662.39"}')),  -- cifras arábigas
                    '{"ok": true, "repetido": true}');
select prueba.igual('otros números ilegibles y un umbral donde SIFEC no tiene',
                    prueba.llamar(prueba.cab('PE', '203.0.113.13'), prueba.hoy() - 1, jsonb_build_array(
                      prueba.f('el_tigre') || '{"UALERTA": "7_00"}',                    -- Python lee 700: ilegible aquí
                      prueba.f('bellavista') || '{"VALOR": "nan"}',                     -- valor que no es número
                      prueba.f('enapu') || '{"VALOR": "\u0661\u0661\u0664.79"}',        -- cifras arábigas: Python lee 114.79
                      prueba.f('biavo') || '{"UALERTA": "1.20"}')),                     -- con umbral donde SIFEC no tiene
                    '{"ok": true, "repetido": true}');
select prueba.igual('valores vacíos, null o "s.d.": se guardan sin valor; una tendencia vacía, sin tendencia',
                    prueba.llamar(prueba.cab('PE', '203.0.113.8'), prueba.hoy() - 1, jsonb_build_array(
                      prueba.f('el_tigre') || '{"VALOR": null, "TENDENCIA": "", "HORA": "21:00"}',
                      prueba.f('biavo') || '{"VALOR": "   ", "HORA": "21:00"}',
                      prueba.f('bellavista') || '{"VALOR": "s.d.", "TENDENCIA": "Sube mucho", "HORA": "21:00"}')),
                    '{"ok": true, "nuevos": 3}');
reset role;
select prueba.igual('los envíos: filas, votos nuevos y descartadas',
                    (select string_agg(row(filas, votos_nuevos, descartadas)::text, ' ' order by id)
                       from privado.relevo_ana_envio
                      where red * 256 + origen in (prueba.de('203.0.113.5', prueba.hoy() - 1),
                                                   prueba.de('203.0.113.12', prueba.hoy() - 1),
                                                   prueba.de('203.0.113.13', prueba.hoy() - 1))),
                    '(8,3,5) (7,0,7) (4,0,4)');
select prueba.igual('los votos de ese origen: las tres filas que calzan, con los nombres que conoce SIFEC',
                    (select string_agg(v.estacion || '/' || v.rio, ', ' order by v.estacion)
                       from privado.relevo_ana_voto v
                      where v.red * 256 + v.origen = prueba.de('203.0.113.5', prueba.hoy() - 1)),
                    E'Amaru Mayu/Madre\u00a0De\u00a0Dios, Palmales/Zarumilla, Santa Ana/Corpacancha');
select prueba.igual('otros umbrales: una marca por hora, fecha, estación y red, para revisarla',
                    (select string_agg(estacion || '/' || rio, ', ' order by estacion) from privado.relevo_ana_umbral
                      where red = prueba.red('203.0.113.0/24', prueba.hoy() - 1) and fecha = prueba.hoy() - 1
                        and hora = date_trunc('hour', hora)),
                    'Bellavista/Napo, Biavo/Biavo, Enapu Perú/Itaya');
select prueba.ok('una fila de una estación conocida que no se puede leer (lejos de su estación, un número ilegible) '
                 'deja la marca fila de su minuto',
                 exists (select 1 from privado.relevo_ana_rechazo
                          where motivo = 'fila' and minuto >= date_trunc('minute', :'t_estaciones'::timestamptz)));
select prueba.igual('lo que llegó de una estación conocida sin ser voto queda como visto: de cada origen y estación, '
                    'su hora',
                    (select string_agg(estacion || ' ' || hora, ', ' order by estacion) from privado.relevo_ana_vista
                      where red * 256 + origen = prueba.de('203.0.113.12', prueba.hoy() - 1)),
                    'Amaru Mayu 07:15, Bellavista 06:00, Biavo 18:00, El Tigre 20:00, Enapu Perú 06:00, Palmales 08:00, '
                    'Santa Ana 19:00');
select prueba.igual('de una estación que SIFEC no conoce no queda nada, ni como visto',
                    (select string_agg(estacion || ' ' || hora, ', ' order by estacion) from privado.relevo_ana_vista
                      where red * 256 + origen = prueba.de('203.0.113.5', prueba.hoy() - 1)),
                    'Bellavista 06:00, Biavo 18:00, Enapu Perú 06:00');
select prueba.ok('ningún voto de una estación que SIFEC no conoce',
                 not exists (select 1 from privado.relevo_ana_voto v
                              where not exists (select 1 from privado.ana_estacion e
                                                 where e.estacion = v.estacion and e.rio = v.rio)));
select prueba.igual('valores vacíos: valor y tendencia null',
                    (select string_agg(estacion || ':' || coalesce(valor::text, 'null') || ':' || coalesce(tendencia, 'null'),
                                       ', ' order by estacion)
                       from privado.relevo_ana_voto where hora = '21:00'),
                    'Bellavista:null:null, Biavo:null:Ascendente, El Tigre:null:null');
-- otros umbrales de una estación: a lo más 2 marcas por hora, fecha y estación (al worker le basta saber si
-- son dos redes o más); lo que no se usó por otros umbrales o por otro valor no deja la marca fila
delete from privado.relevo_ana_rechazo where motivo = 'fila';
set role anon;
select format($f$select prueba.igual('otros umbrales de Amaru Mayu desde la red %s: no es un voto',
                prueba.llamar(prueba.cab('PE', %L), prueba.hoy() - 1,
                              jsonb_build_array(prueba.f('amaru_mayu') || '{"UALERTA": "17500.00"}')),
                '{"ok": true, "repetido": true}')$f$, n, ip)
  from (values (1, '2001:db8:e:1::1'), (2, '2001:db8:f:1::1'), (3, '2001:db8:10:1::1')) v (n, ip) \gexec
select prueba.igual('otro valor para una hora que su red ya votó: no es un voto',
                    prueba.llamar(prueba.cab('PE', '203.0.113.21'), prueba.hoy() - 1,
                                  jsonb_build_array(prueba.f('santa_ana') || '{"VALOR": "0.30"}')),
                    '{"ok": true, "repetido": true}');
reset role;
select prueba.igual('otros umbrales: la tercera red no escribe otra marca (a lo más 2 por hora, fecha y estación)',
                    (select count(*) from privado.relevo_ana_umbral
                      where estacion = 'Amaru Mayu' and fecha = prueba.hoy() - 1
                        and hora = (select max(hora) from privado.relevo_ana_umbral where estacion = 'Amaru Mayu')),
                    2::bigint);
select prueba.igual('otros umbrales u otro valor no dejan la marca fila (no son algo que SIFEC no pueda leer)',
                    prueba.rechazos('fila'), 0::bigint);
select prueba.igual('pero sí quedan como vistos',
                    (select string_agg(estacion || ' ' || hora, ', ' order by estacion) from privado.relevo_ana_vista
                      where red * 256 + origen in (prueba.de('2001:db8:10:1::1', prueba.hoy() - 1),
                                                   prueba.de('203.0.113.21', prueba.hoy() - 1))),
                    'Amaru Mayu 07:15, Santa Ana 19:00');

-- ===========================================================================
-- Un voto por estación en cada envío
-- ===========================================================================
\echo '-- una por estación'
-- (de la red 192.0.2.0/24, que ya votó esas horas con esos valores: no son horas nuevas para su red)
set role anon;
select prueba.igual('la misma estación dos veces en un envío: un solo voto por estación',
                    prueba.llamar(prueba.cab('PE', '192.0.2.99'), prueba.hoy() - 1, jsonb_build_array(
                      prueba.f('palmales') || '{"HORA": "07:00", "VALOR": "60.00"}',
                      prueba.f('palmales'),                                             -- 08:00: la más nueva
                      prueba.f('palmales') || '{"HORA": "06:00", "VALOR": "59.00"}',
                      prueba.f('el_tigre'),                                             -- 20:00 dos veces: la primera
                      prueba.f('el_tigre') || '{"VALOR": "999.99"}')),
                    '{"ok": true, "nuevos": 2}');
reset role;
select prueba.igual('de la estación repetida queda la hora más nueva y, entre iguales, la primera',
                    (select string_agg(estacion || ' ' || hora || ' ' || valor, ', ' order by estacion)
                       from privado.relevo_ana_voto
                      where red * 256 + origen = prueba.de('192.0.2.99', prueba.hoy() - 1)),
                    'El Tigre 20:00 192.14, Palmales 08:00 61.85');
select prueba.igual('ese envío: 5 filas, 2 votos nuevos, 3 descartadas (las repetidas)',
                    (select row(filas, votos_nuevos, descartadas)::text from privado.relevo_ana_envio
                      where red * 256 + origen = prueba.de('192.0.2.99', prueba.hoy() - 1)),
                    '(5,2,3)');

-- ===========================================================================
-- Una hora nueva por estación: cada origen, una en cada hora de reloj; su red, tres; un valor por lectura
-- ===========================================================================
\echo '-- una hora nueva por hora'
set role anon;
select prueba.igual('un origen vota una hora nueva de Palmales',
                    prueba.llamar(prueba.cab('PE', '2001:db8:a:1::1'), prueba.hoy() - 1,
                                  jsonb_build_array(prueba.f('palmales') || '{"HORA": "09:00"}')),
                    '{"ok": true, "nuevos": 1}');
select prueba.igual('otra hora nueva de Palmales del mismo origen en la misma hora de reloj: no es un voto',
                    prueba.llamar(prueba.cab('PE', '2001:db8:a:1::1'), prueba.hoy() - 1,
                                  jsonb_build_array(prueba.f('palmales') || '{"HORA": "10:00"}')),
                    '{"ok": true, "repetido": true}');
select prueba.igual('otro origen de esa red sí (una red suma hasta tres horas nuevas por hora de reloj)',
                    prueba.llamar(prueba.cab('PE', '2001:db8:a:2::1'), prueba.hoy() - 1,
                                  jsonb_build_array(prueba.f('palmales') || '{"HORA": "10:00"}')),
                    '{"ok": true, "nuevos": 1}');
select prueba.igual('la tercera hora nueva de la red, de otro origen, también',
                    prueba.llamar(prueba.cab('PE', '2001:db8:a:3::1'), prueba.hoy() - 1,
                                  jsonb_build_array(prueba.f('palmales') || '{"HORA": "11:00"}')),
                    '{"ok": true, "nuevos": 1}');
select prueba.igual('la cuarta no: nadie corre la hora de una estación cada pocos minutos',
                    prueba.llamar(prueba.cab('PE', '2001:db8:a:4::1'), prueba.hoy() - 1,
                                  jsonb_build_array(prueba.f('palmales') || '{"HORA": "12:00"}')),
                    '{"ok": true, "repetido": true}');
select prueba.igual('una hora que su red ya votó, con el mismo valor, sí; y otra estación también',
                    prueba.llamar(prueba.cab('PE', '2001:db8:a:4::1'), prueba.hoy() - 1,
                                  jsonb_build_array(prueba.f('palmales') || '{"HORA": "09:00"}', prueba.f('el_tigre'))),
                    '{"ok": true, "nuevos": 2}');
select prueba.igual('otro valor para una hora que su red ya votó, no: una red vota un solo valor por lectura',
                    prueba.llamar(prueba.cab('PE', '2001:db8:a:5::1'), prueba.hoy() - 1,
                                  jsonb_build_array(prueba.f('palmales') || '{"HORA": "09:00", "VALOR": "70.00"}')),
                    '{"ok": true, "repetido": true}');
select prueba.igual('otra red no se ve frenada',
                    prueba.llamar(prueba.cab('PE', '2001:db8:b:1::1'), prueba.hoy() - 1,
                                  jsonb_build_array(prueba.f('palmales') || '{"HORA": "12:00"}')),
                    '{"ok": true, "nuevos": 1}');
select prueba.igual('una hora anterior que no es voto no baja la hora vista',
                    prueba.llamar(prueba.cab('PE', '2001:db8:a:1::1'), prueba.hoy() - 1,
                                  jsonb_build_array(prueba.f('palmales') || '{"HORA": "08:30"}')),
                    '{"ok": true, "repetido": true}');
reset role;
select prueba.igual('lo que no fue voto quedó como visto: de cada origen de la red, la hora más nueva que mandó así',
                    (select string_agg(hora, ',' order by hora) from privado.relevo_ana_vista
                      where estacion = 'Palmales' and red = prueba.red('2001:db8:a::/48', prueba.hoy() - 1)),
                    '09:00,10:00,12:00');
select prueba.igual('el envío de la hora que no fue voto: la fila calza, ningún voto nuevo, nada descartado',
                    (select row(filas, votos_nuevos, descartadas)::text from privado.relevo_ana_envio
                      where red * 256 + origen = prueba.de('2001:db8:a:1::1', prueba.hoy() - 1)
                      order by id offset 1 limit 1),
                    '(1,0,0)');
-- pasa la hora de reloj: los votos de esa red ya son de una hora anterior
update privado.relevo_ana_voto set recibido = recibido - interval '61 minutes'
 where red = prueba.red('2001:db8:a::/48', prueba.hoy() - 1);
set role anon;
select prueba.igual('en la hora siguiente, ese origen ya puede sumar otra hora nueva de Palmales',
                    prueba.llamar(prueba.cab('PE', '2001:db8:a:1::1'), prueba.hoy() - 1,
                                  jsonb_build_array(prueba.f('palmales') || '{"HORA": "12:00"}')),
                    '{"ok": true, "nuevos": 1}');
select prueba.igual('y no una más en esa misma hora',
                    prueba.llamar(prueba.cab('PE', '2001:db8:a:1::1'), prueba.hoy() - 1,
                                  jsonb_build_array(prueba.f('palmales') || '{"HORA": "13:00"}')),
                    '{"ok": true, "repetido": true}');
reset role;
select prueba.igual('los votos de Palmales de esa red',
                    (select string_agg(hora, ',' order by hora) from privado.relevo_ana_voto
                      where estacion = 'Palmales' and red = prueba.red('2001:db8:a::/48', prueba.hoy() - 1)),
                    '09:00,09:00,10:00,11:00,12:00');

-- ===========================================================================
-- Horas de hoy: recién pasada sí, todavía no llega no (sin holgura)
-- ===========================================================================
\echo '-- horas'
select (now() at time zone 'America/Lima')::time between time '00:05' and time '23:50' as hay_horas,
       to_char((now() at time zone 'America/Lima') + interval '3 minutes', 'HH24:MI') as hora_futura,
       to_char((now() at time zone 'America/Lima') - interval '2 minutes', 'HH24:MI') as hora_pasada \gset
\if :hay_horas
set role anon;
select prueba.igual('una hora de hoy que todavía no llega (3 min adelante) no se guarda',
                    prueba.llamar(prueba.cab('PE', '203.0.113.6'), prueba.hoy(),
                                  jsonb_build_array(prueba.f('el_tigre') || jsonb_build_object('HORA', :'hora_futura'))),
                    '{"ok": true, "repetido": true}');
select prueba.igual('una hora de hoy recién pasada sí',
                    prueba.llamar(prueba.cab('PE', '203.0.113.6'), prueba.hoy(),
                                  jsonb_build_array(prueba.f('el_tigre') || jsonb_build_object('HORA', :'hora_pasada'))),
                    '{"ok": true, "nuevos": 1}');
reset role;
\else
\echo 'omitidas: las llamadas con una hora de hoy recién pasada y que todavía no llega (muy cerca de la medianoche de Lima); relevo_ana_ya_paso se probó arriba'
\endif

-- ===========================================================================
-- Textos enormes y la versión
-- ===========================================================================
\echo '-- textos'
set role anon;
select prueba.igual('una fila con textos enormes se guarda (sin ellos: no son del voto)',
                    prueba.llamar(prueba.cab('PE', '198.51.100.77'), prueba.hoy() - 1, jsonb_build_array(
                      prueba.f('bellavista') || jsonb_build_object(
                        'DEPARTAMENTO', repeat('x', 5000), 'PROVINCIA', repeat('ñ', 3000), 'DISTRITO', repeat('d', 200),
                        'OPERADOR', repeat('o', 1000), 'UNIDADMEDIDA', repeat('m', 500), 'TENDENCIA', repeat('t', 300),
                        'IDESTACION', repeat('i', 9000))),
                                  repeat('v', 50)),
                    '{"ok": true, "nuevos": 1}');
select prueba.igual('un valor enorme no es un número: no se guarda',
                    prueba.llamar(prueba.cab('PE', '203.0.113.10'), prueba.hoy() - 1, jsonb_build_array(
                      prueba.f('enapu') || jsonb_build_object('VALOR', '   ' || repeat('9', 400) || '   '))),
                    '{"ok": true, "repetido": true}');
reset role;
select prueba.igual('el voto de la fila con textos enormes: su valor y sin tendencia',
                    (select row(valor, tendencia)::text from privado.relevo_ana_voto
                      where red * 256 + origen = prueba.de('198.51.100.77', prueba.hoy() - 1)), '(89.01,)');
select prueba.igual('la versión, hasta 20 caracteres',
                    (select version from privado.relevo_ana_envio
                      where red * 256 + origen = prueba.de('198.51.100.77', prueba.hoy() - 1)),
                    repeat('v', 20));
select prueba.igual('el envío del valor enorme: una fila descartada',
                    (select row(filas, votos_nuevos, descartadas)::text from privado.relevo_ana_envio
                      where red * 256 + origen = prueba.de('203.0.113.10', prueba.hoy() - 1)),
                    '(1,0,1)');

-- ===========================================================================
-- La cuenta de votos, bytes y envíos sigue a las tablas
-- ===========================================================================
\echo '-- cuenta'
select prueba.ok('la cuenta: los votos, los bytes (de votos y de lo visto) y los envíos de las tablas',
                 (select c.votos = (select count(*) from privado.relevo_ana_voto)
                         and c.bytes = prueba.bytes() and c.bytes > 0
                         and c.envios = (select count(*) from privado.relevo_ana_envio) and c.envios > 0
                         and exists (select 1 from privado.relevo_ana_vista)
                    from privado.relevo_ana_cuenta c));
update privado.relevo_ana_voto set visto = now();
update privado.relevo_ana_vista set visto = now(), hora = hora;
select prueba.ok('anotar visto (o la misma hora de lo visto) no cambia los bytes',
                 (select c.bytes = prueba.bytes() from privado.relevo_ana_cuenta c));
begin;
truncate privado.relevo_ana_voto;
select c.bytes as bytes_sin_votos, prueba.bytes() as bytes_de_lo_visto from privado.relevo_ana_cuenta c \gset
truncate privado.relevo_ana_vista;
truncate privado.relevo_ana_envio;
select votos as cuenta_vaciada, bytes as bytes_vaciados, envios as envios_vaciados from privado.relevo_ana_cuenta \gset
rollback;
select prueba.ok('vaciar los votos deja los bytes de lo visto',
                 :bytes_sin_votos::bigint = :bytes_de_lo_visto::bigint and :bytes_de_lo_visto::bigint > 0);
select prueba.igual('vaciar las tablas deja la cuenta en cero',
                    array[:cuenta_vaciada, :bytes_vaciados, :envios_vaciados]::bigint[], array[0, 0, 0]::bigint[]);
select prueba.ok('lo deshecho no cambia la cuenta',
                 (select c.votos = (select count(*) from privado.relevo_ana_voto)
                         and c.envios = (select count(*) from privado.relevo_ana_envio)
                    from privado.relevo_ana_cuenta c));

-- ===========================================================================
-- Límites: por origen, por red, votos nuevos por red y entre todos, y los techos de bytes y de envíos
-- ===========================================================================
\echo '-- límites'
set role anon;
select prueba.igual('200 filas sí entran (ninguna calza: no deja votos)',
                    prueba.llamar(prueba.cab('PE', '198.51.100.50'), prueba.hoy() - 1,
                                  (select jsonb_agg(prueba.f('palmales') || jsonb_build_object('ESTACION', 'Inventada ' || i))
                                     from generate_series(1, 200) i)),
                    '{"ok": true, "repetido": true}');
reset role;
select prueba.igual('el envío de 200 filas: 200 descartadas',
                    (select row(filas, votos_nuevos, descartadas)::text from privado.relevo_ana_envio
                      where red * 256 + origen = prueba.de('198.51.100.50', prueba.hoy() - 1)),
                    '(200,0,200)');

-- por origen: seis envíos por hora (cada uno es una transacción aparte, como en PostgREST)
set role anon;
select format($f$select prueba.igual('límite por origen: envío %s de 6',
                prueba.llamar(prueba.cab('PE', '198.51.100.20'), prueba.hoy(), '[]'), '{"ok": true, "repetido": true}')$f$, i)
  from generate_series(1, 6) i \gexec
select prueba.igual('límite por origen: el séptimo de la hora',
                    prueba.llamar(prueba.cab('PE', '198.51.100.20'), prueba.hoy(), '[]'),
                    '{"ok": false, "motivo": "limite"}');
select prueba.igual('límite por origen: con la otra fecha es otro origen (otra sal)',
                    prueba.llamar(prueba.cab('PE', '198.51.100.20'), prueba.hoy() - 1, '[]'),
                    '{"ok": true, "repetido": true}');
select prueba.igual('límite por origen: otro origen sigue pudiendo',
                    prueba.llamar(prueba.cab('PE', '198.51.100.21'), prueba.hoy(), '[]'),
                    '{"ok": true, "repetido": true}');
select prueba.igual('un "[]" de hoy de una red que no mandó el de ayer',
                    prueba.llamar(prueba.cab('PE', '2001:db8:d:1::1'), prueba.hoy(), '[]'),
                    '{"ok": true, "repetido": true}');
reset role;
select prueba.igual('límite por origen: los rechazados no se guardan',
                    (select count(*) from privado.relevo_ana_envio
                      where red * 256 + origen = prueba.de('198.51.100.20', prueba.hoy())),
                    6::bigint);
update privado.relevo_ana_envio set recibido = recibido - interval '61 minutes'
 where red * 256 + origen = prueba.de('198.51.100.20', prueba.hoy());
set role anon;
select prueba.igual('límite por origen: pasada la hora vuelve a poder',
                    prueba.llamar(prueba.cab('PE', '198.51.100.20'), prueba.hoy(), '[]'),
                    '{"ok": true, "repetido": true}');
reset role;
select prueba.ok('un "[]" de hoy anota si su red (con la sal de ayer) mandó el de ayer con filas que calzaron en '
                 'las 2 h anteriores (con_ayer), sin guardar cuál era; uno de ayer o con filas, no',
                 (select count(*) = 7 and bool_and(con_ayer) from privado.relevo_ana_envio
                   where red * 256 + origen = prueba.de('198.51.100.20', prueba.hoy()))
                 and (select not con_ayer from privado.relevo_ana_envio
                       where red * 256 + origen = prueba.de('2001:db8:d:1::1', prueba.hoy()))
                 and (select bool_and(not con_ayer) from privado.relevo_ana_envio
                       where fecha = prueba.hoy() - 1 or filas > 0));

-- por red: 60 envíos por hora (con envíos de relleno de otros orígenes de la misma /48)
set role anon;
select prueba.igual('la red 2001:db8:5::/48 manda su primer envío',
                    prueba.llamar(prueba.cab('PE', '2001:db8:5:1::1'), prueba.hoy() - 1, '[]'),
                    '{"ok": true, "repetido": true}');
reset role;
insert into privado.relevo_ana_envio (recibido, fecha, origen, red, version, filas, votos_nuevos)
select now() - interval '10 minutes', prueba.hoy() - 1, prueba.o('relleno de red ' || i),
       prueba.red('2001:db8:5::/48', prueba.hoy() - 1), 'relleno', 0, 0
  from generate_series(1, 59) i;
set role anon;
select prueba.igual('límite por red: el envío 61 de la hora, de un origen nuevo de esa red',
                    prueba.llamar(prueba.cab('PE', '2001:db8:5:2::1'), prueba.hoy() - 1, prueba.reporte()),
                    '{"ok": false, "motivo": "limite_red"}');
select prueba.igual('límite por red: otra red sigue pudiendo',
                    prueba.llamar(prueba.cab('PE', '2001:db8:6:1::1'), prueba.hoy() - 1, '[]'),
                    '{"ok": true, "repetido": true}');
reset role;
select prueba.ok('límite por red: el rechazado no deja envío, ni votos, ni vistos',
                 not exists (select 1 from privado.relevo_ana_envio
                              where red * 256 + origen = prueba.de('2001:db8:5:2::1', prueba.hoy() - 1))
                 and not exists (select 1 from privado.relevo_ana_vista
                                  where red * 256 + origen = prueba.de('2001:db8:5:2::1', prueba.hoy() - 1)));
delete from privado.relevo_ana_envio where version = 'relleno';

-- votos nuevos por red: 2 000 por hora; lo ya votado no gasta. Si no deja, el envío se guarda igual, sin votos
-- nuevos y con sus filas como vistas (cuenta que esa red mandó el reporte y lo que vio)
set role anon;
select prueba.igual('la red 2001:db8:7::/48 vota el reporte',
                    prueba.llamar(prueba.cab('PE', '2001:db8:7:2::1'), prueba.hoy() - 1, prueba.reporte()),
                    '{"ok": true, "nuevos": 7}');
reset role;
insert into privado.relevo_ana_envio (recibido, fecha, origen, red, version, filas, votos_nuevos)
select now() - interval '10 minutes', prueba.hoy() - 1, prueba.o('relleno de votos ' || i),
       prueba.red('2001:db8:7::/48', prueba.hoy() - 1), 'relleno', 200, 200
  from generate_series(1, 10) i;
set role anon;
select prueba.igual('votos nuevos por red: con 2 000 en la hora, un origen nuevo de esa red no suma votos',
                    prueba.llamar(prueba.cab('PE', '2001:db8:7:3::1'), prueba.hoy() - 1, prueba.reporte()),
                    '{"ok": false, "motivo": "limite_red"}');
select prueba.igual('votos nuevos por red: el que repite lo que ya votó sí (no son votos nuevos)',
                    prueba.llamar(prueba.cab('PE', '2001:db8:7:2::1'), prueba.hoy() - 1, prueba.reporte()),
                    '{"ok": true, "repetido": true}');
reset role;
select prueba.igual('votos nuevos por red: el envío del que no sumó votos se guarda igual, sin votos nuevos',
                    (select row(filas, votos_nuevos, descartadas)::text from privado.relevo_ana_envio
                      where red * 256 + origen = prueba.de('2001:db8:7:3::1', prueba.hoy() - 1)),
                    '(7,0,0)');
select prueba.igual('votos nuevos por red: sus filas quedan como vistas (con su hora)',
                    (select count(*) from privado.relevo_ana_vista
                      where red * 256 + origen = prueba.de('2001:db8:7:3::1', prueba.hoy() - 1)
                        and not exists (select 1 from privado.relevo_ana_voto v
                                         where v.red * 256 + v.origen = prueba.de('2001:db8:7:3::1', prueba.hoy() - 1))),
                    7::bigint);
delete from privado.relevo_ana_envio where version = 'relleno';

-- votos nuevos entre todos: 40 000 por hora (relleno de 200 redes distintas), salvo los primeros 500 de cada red
-- en la hora: una red con pocos teléfonos nunca queda afuera
insert into privado.relevo_ana_envio (recibido, fecha, origen, red, version, filas, votos_nuevos)
select now() - interval '10 minutes', prueba.hoy() - 1, prueba.o('relleno global ' || i),
       prueba.b('red de relleno global ' || i), 'relleno', 200, 200
  from generate_series(1, 200) i
union all
select now() - interval '10 minutes', prueba.hoy() - 1, prueba.o('relleno de la red 8 ' || i),
       prueba.red('2001:db8:8::/48', prueba.hoy() - 1), 'relleno', 200, 200
  from generate_series(1, 3) i;
set role anon;
select prueba.igual('límite global: con 40 000 votos nuevos en la hora, una red que ya sumó 600 no suma más',
                    prueba.llamar(prueba.cab('PE', '2001:db8:8:1::1'), prueba.hoy() - 1, prueba.reporte()),
                    '{"ok": false, "motivo": "limite_global"}');
select prueba.igual('límite global: una red con menos de 500 votos nuevos en la hora sí entra',
                    prueba.llamar(prueba.cab('PE', '2001:db8:c:1::1'), prueba.hoy() - 1, prueba.reporte()),
                    '{"ok": true, "nuevos": 7}');
select prueba.igual('límite global: un envío sin votos nuevos sí (no espera ni gasta)',
                    prueba.llamar(prueba.cab('PE', '192.0.2.10'), prueba.hoy() - 1, prueba.reporte()),
                    '{"ok": true, "repetido": true}');
reset role;
select prueba.ok('límite global: el envío que no sumó votos se guarda igual, con sus filas como vistas',
                 (select row(filas, votos_nuevos, descartadas)::text = '(7,0,0)' from privado.relevo_ana_envio
                   where red * 256 + origen = prueba.de('2001:db8:8:1::1', prueba.hoy() - 1))
                 and (select count(*) = 7 from privado.relevo_ana_vista
                       where red * 256 + origen = prueba.de('2001:db8:8:1::1', prueba.hoy() - 1)));
update privado.relevo_ana_envio set recibido = now() - interval '61 minutes' where version = 'relleno';
set role anon;
select prueba.igual('límite global: los de hace más de una hora ya no cuentan',
                    prueba.llamar(prueba.cab('PE', '2001:db8:8:1::1'), prueba.hoy() - 1, prueba.reporte()),
                    '{"ok": true, "nuevos": 7}');
reset role;
delete from privado.relevo_ana_envio where version = 'relleno';

-- el techo: 32 MiB de votos y vistos guardados (la cuenta de bytes). Lleno, no cabe nada nuevo (ni votos ni
-- vistos), pero un envío con votos nuevos no se corta antes de guardar: se guarda el envío (cuenta en lo que
-- mandó su red y, sin sus votos, contradice lo más nuevo), lo que el origen ya había votado se anota como
-- visto otra vez y responde lleno. Antes de llenarlo, un origen nuevo vota Palmales (su visto, 10 min atrás).
set role anon;
select prueba.igual('techo: antes de llenarlo, un origen vota Palmales',
                    prueba.llamar(prueba.cab('PE', '2001:db8:11:1::1'), prueba.hoy() - 1, prueba.filas('palmales')),
                    '{"ok": true, "nuevos": 1}');
reset role;
update privado.relevo_ana_voto set visto = visto - interval '10 minutes'
 where red * 256 + origen = prueba.de('2001:db8:11:1::1', prueba.hoy() - 1);
update privado.relevo_ana_cuenta set bytes = 32 * 1024 * 1024;
set role anon;
select prueba.igual('techo: lleno, no entra un voto nuevo',
                    prueba.llamar(prueba.cab('PE', '2001:db8:9:1::1'), prueba.hoy() - 1, prueba.reporte()),
                    '{"ok": false, "motivo": "lleno"}');
select prueba.igual('techo: lleno, lo ya votado más un voto nuevo',
                    prueba.llamar(prueba.cab('PE', '2001:db8:11:1::1'), prueba.hoy() - 1,
                                  prueba.filas('palmales', 'el_tigre')),
                    '{"ok": false, "motivo": "lleno"}');
select prueba.igual('techo: un envío sin votos nuevos sí',
                    prueba.llamar(prueba.cab('PE', '192.0.2.10'), prueba.hoy() - 1, prueba.reporte()),
                    '{"ok": true, "repetido": true}');
select prueba.igual('techo: un envío que dejaría algo como visto, también (sin lo visto)',
                    prueba.llamar(prueba.cab('PE', '2001:db8:9:3::1'), prueba.hoy() - 1,
                                  jsonb_build_array(prueba.f('biavo') || '{"LATITUD": "-7.260900"}')),
                    '{"ok": true, "repetido": true}');
reset role;
select prueba.ok('techo: el envío lleno se guarda igual, sin votos nuevos ni vistos',
                 (select row(filas, votos_nuevos, descartadas)::text = '(7,0,0)' from privado.relevo_ana_envio
                   where red * 256 + origen = prueba.de('2001:db8:9:1::1', prueba.hoy() - 1))
                 and not exists (select 1 from privado.relevo_ana_voto
                                  where red * 256 + origen = prueba.de('2001:db8:9:1::1', prueba.hoy() - 1))
                 and not exists (select 1 from privado.relevo_ana_vista
                                  where red * 256 + origen = prueba.de('2001:db8:9:1::1', prueba.hoy() - 1)));
select prueba.ok('techo: lleno, lo ya votado se anota como visto otra vez; el voto nuevo no entra ni como visto',
                 (select row(filas, votos_nuevos, descartadas)::text from privado.relevo_ana_envio
                   where red * 256 + origen = prueba.de('2001:db8:11:1::1', prueba.hoy() - 1)
                   order by recibido desc limit 1) = '(2,0,0)'
                 and (select string_agg(estacion, ',') || ' ' || bool_and(visto > now() - interval '1 minute')
                        from privado.relevo_ana_voto
                       where red * 256 + origen = prueba.de('2001:db8:11:1::1', prueba.hoy() - 1)) = 'Palmales true'
                 and not exists (select 1 from privado.relevo_ana_vista
                                  where red * 256 + origen = prueba.de('2001:db8:11:1::1', prueba.hoy() - 1)));
select prueba.ok('techo: lo visto del otro tampoco entra (su envío, sí)',
                 exists (select 1 from privado.relevo_ana_envio
                          where red * 256 + origen = prueba.de('2001:db8:9:3::1', prueba.hoy() - 1))
                 and not exists (select 1 from privado.relevo_ana_vista
                                  where red * 256 + origen = prueba.de('2001:db8:9:3::1', prueba.hoy() - 1)));
update privado.relevo_ana_cuenta set bytes = 32 * 1024 * 1024 - 1;
set role anon;
select prueba.igual('techo: con un byte menos que el techo vuelve a entrar',
                    prueba.llamar(prueba.cab('PE', '2001:db8:9:1::1'), prueba.hoy() - 1, prueba.reporte()),
                    '{"ok": true, "nuevos": 7}');
reset role;
update privado.relevo_ana_cuenta set bytes = prueba.bytes();

-- el techo de envíos: 200 000 guardados (la cuenta de envíos); se revisa antes que lo demás del envío
select count(*) as envios_antes from privado.relevo_ana_envio \gset
update privado.relevo_ana_cuenta set envios = 200000;
set role anon;
select prueba.igual('techo de envíos: lleno, no entra ni un envío sin filas',
                    prueba.llamar(prueba.cab('PE', '198.51.100.88'), prueba.hoy() - 1, '[]'),
                    '{"ok": false, "motivo": "lleno"}');
reset role;
select prueba.igual('techo de envíos: el rechazado no deja envío', (select count(*) from privado.relevo_ana_envio),
                    :envios_antes::bigint);
update privado.relevo_ana_cuenta set envios = 199999;
set role anon;
select prueba.igual('techo de envíos: con uno menos que el techo vuelve a entrar',
                    prueba.llamar(prueba.cab('PE', '198.51.100.88'), prueba.hoy() - 1, '[]'),
                    '{"ok": true, "repetido": true}');
reset role;
select prueba.igual('techo de envíos: la cuenta sigue al envío', (select envios from privado.relevo_ana_cuenta),
                    200000::bigint);
update privado.relevo_ana_cuenta set envios = (select count(*) from privado.relevo_ana_envio);
select prueba.ok('los rechazos por límite y por los techos: la marca de su minuto',
                 (select bool_and(prueba.rechazos(m) between 1 and 2)
                    from unnest(array['limite', 'limite_red', 'limite_global', 'lleno']) m));

-- ===========================================================================
-- Permisos: anon y authenticated no tocan nada del esquema privado
-- ===========================================================================
\echo '-- permisos'
set role anon;
select prueba.no_puede_nada();
reset role;
select prueba.ok('anon no lee ni escribe las tablas nuevas ni usa las funciones de ayuda', true);
set role authenticated;
select prueba.no_puede_nada();
reset role;
select prueba.ok('authenticated tampoco', true);
set role otro;
do $$
begin
  perform public.relevo_ana(current_date, '[]'::jsonb, null);
  raise exception 'FALLA: un rol sin permiso pudo llamar relevo_ana';
exception when insufficient_privilege then
  null;
end $$;
reset role;
select prueba.ok('un rol sin permiso no puede llamar relevo_ana', true);

-- ===========================================================================
-- La IP no queda en ninguna columna ni en ningún texto
-- ===========================================================================
\echo '-- la IP'
do $$
declare
  t regclass;
  n bigint;
begin
  for t in select c.oid::regclass from pg_class c join pg_namespace s on s.oid = c.relnamespace
            where s.nspname in ('privado', 'public') and c.relkind = 'r' loop
    execute format('select count(*) from %s x where x::text ~ %L', t,
                   '192\.0\.2|198\.51\.100|203\.0\.113|2001:db8|ffff:') into n;
    if n > 0 then
      raise exception 'FALLA: % filas de % guardan una IP o parte de ella', n, t;
    end if;
  end loop;
end $$;
select prueba.ok('ninguna IP ni prefijo de red en las tablas de privado y public', true);
select prueba.ok('ninguna IP en los comentarios ni en el código de las tablas y funciones',
                 not exists (select 1 from pg_description d
                              where d.description ~ '192\.0\.2|198\.51\.100|203\.0\.113|2001:db8')
                 and not exists (select 1 from pg_proc p
                                  where p.pronamespace in ('privado'::regnamespace, 'public'::regnamespace)
                                    and p.prosrc ~ '192\.0\.2|198\.51\.100|203\.0\.113|2001:db8'));
select prueba.ok('origen y red: enteros de 8 y 16 bits',
                 (select bool_and(origen between 0 and 255 and red between 0 and 65535) from privado.relevo_ana_envio)
                 and (select bool_and(origen between 0 and 255 and red between 0 and 65535) from privado.relevo_ana_voto)
                 and (select bool_and(origen between 0 and 255 and red between 0 and 65535)
                        from privado.relevo_ana_vista));

-- ===========================================================================
-- Las sentencias del worker (backend/ingesta/relevo_comunidad.py y guardar.py), tal cual
-- ===========================================================================
\echo '-- worker'
-- sql: relevo_comunidad.SQL_HAY_TABLAS
prepare hay_tablas as select to_regclass('privado.relevo_ana_voto') is not null and
  to_regclass('privado.relevo_ana_envio') is not null and to_regclass('privado.relevo_ana_vista') is not null and
  to_regclass('privado.ana_estacion') is not null and to_regclass('privado.relevo_ana_rechazo') is not null and
  to_regclass('privado.relevo_ana_umbral') is not null and to_regclass('privado.relevo_ana_cuenta') is not null
  and to_regclass('privado.relevo_sal') is not null;
-- sql: relevo_comunidad.SQL_ESTACIONES
prepare estaciones as update privado.ana_estacion e set lat = n.lat, lon = n.lon, umbral_alerta = n.umbral_alerta,
  umbral_emergencia = n.umbral_emergencia, departamento = n.departamento, provincia = n.provincia, unidad =
  n.unidad, actualizada = now() from (select distinct on (c.estacion, coalesce(c.rio, '')) c.estacion,
  coalesce(c.rio, '') as rio, c.lat, c.lon, c.umbral_alerta, c.umbral_emergencia, c.departamento, c.provincia,
  c.unidad from public.lectura_caudal c where c.fecha >= $1 and c.estacion <> '' and c.lat is not null and c.lon
  is not null and c.origen is null order by c.estacion, coalesce(c.rio, ''), c.fecha desc, c.hora desc, c.id desc)
  n where e.estacion = n.estacion and e.rio = n.rio and (e.lat, e.lon, e.umbral_alerta, e.umbral_emergencia,
  e.departamento, e.provincia, e.unidad) is distinct from (n.lat, n.lon, n.umbral_alerta, n.umbral_emergencia,
  n.departamento, n.provincia, n.unidad);
-- sql: relevo_comunidad.SQL_LATIDOS
prepare latidos as select servicio, ts, resumen, now() from latido where servicio in ('ingesta', 'ana');
-- sql: relevo_comunidad.SQL_ENVIOS
prepare envios as select fecha, count(*), max(recibido) filter (where filas > descartadas), max(recibido) filter
  (where filas = 0 and con_ayer), max(recibido) filter (where filas > 0 and filas = descartadas), now() from
  privado.relevo_ana_envio where fecha between $1 and $2 group by fecha, red;
-- sql: relevo_comunidad.SQL_FORMAS
prepare formas as with mandaron as materialized (select fecha, red, origen, ultimo from (select fecha, red, origen,
  ultimo, row_number() over (partition by fecha, red order by ultimo desc, origen) as n from (select fecha, red,
  origen, max(recibido) as ultimo from privado.relevo_ana_envio where fecha between $1 and $2 and (filas = 0 or
  filas > descartadas) group by fecha, red, origen) m) o where n <= $3), votos as materialized (select dense_rank()
  over (order by fecha, estacion, rio) as est, fecha, estacion, rio, hora, valor, tendencia, red, origen, recibido,
  visto from privado.relevo_ana_voto where fecha between $4 and $5), estaciones as materialized (select distinct
  est, fecha, estacion, rio from votos), vio as materialized (select est, red, origen, max(hora) as hora, max(visto)
  as visto from (select est, red, origen, hora, visto from votos union all select e.est, s.red, s.origen, s.hora,
  s.visto from privado.relevo_ana_vista s join estaciones e on e.fecha = s.fecha and e.estacion = s.estacion and
  e.rio = s.rio) x group by est, red, origen), vistas as materialized (select e.est, m.red, m.origen, m.ultimo,
  s.hora, s.visto from estaciones e join mandaron m on m.fecha = e.fecha left join vio s on s.est = e.est and s.red
  = m.red and s.origen = m.origen), por_forma as materialized (select dense_rank() over (order by est, hora, valor,
  tendencia) as id, est, hora, valor, tendencia, red, primero from (select est, hora, valor, tendencia, red,
  min(recibido) as primero from votos group by est, hora, valor, tendencia, red) v), formas as materialized (select
  id, est, hora, valor, tendencia, count(*) as redes, (array_agg(primero order by primero))[$6] as confirmada_en
  from por_forma group by id, est, hora, valor, tendencia), en_contra as (select f.id, v.red, greatest(v.ultimo,
  v.visto) > f.confirmada_en + make_interval(mins => $7) and not coalesce(v.hora >= f.hora and v.visto >
  f.confirmada_en + make_interval(mins => $8), false) as despues, not coalesce(v.hora >= f.hora and v.visto >
  f.confirmada_en, false) as ya from formas f join vistas v on v.est = f.est and v.ultimo > f.confirmada_en where
  not coalesce(v.hora >= f.hora and v.visto > f.confirmada_en, false) or not coalesce(v.hora >= f.hora and v.visto >
  f.confirmada_en + make_interval(mins => $9), false)), contra as (select id, count(distinct red) filter (where
  despues) as contra, count(distinct red) filter (where ya) as ya from en_contra group by id), pendientes as (select
  f.id, count(*) as pendientes from formas f join (select est, red, max(ultimo) as ultimo from vistas group by est,
  red) r on r.est = f.est and r.ultimo >= f.confirmada_en - make_interval(mins => $10) where not exists (select 1
  from por_forma p where p.id = f.id and p.red = r.red) group by f.id) select e.fecha, e.estacion, e.rio, f.hora,
  f.valor, f.tendencia, f.redes, f.confirmada_en, now() - f.confirmada_en, coalesce(c.contra, 0), coalesce(c.ya, 0),
  coalesce(p.pendientes, 0), a.estacion is not null, a.lat, a.lon, a.umbral_alerta, a.umbral_emergencia,
  a.departamento, a.provincia, a.unidad from formas f join estaciones e on e.est = f.est left join contra c on c.id
  = f.id left join pendientes p on p.id = f.id left join privado.ana_estacion a on a.estacion = e.estacion and a.rio
  = e.rio;
-- sql: relevo_comunidad.SQL_LIMITE
prepare limite as with antes as materialized (select current_setting('statement_timeout') as t) select t,
  set_config('statement_timeout', $1, true) from antes;
-- sql: relevo_comunidad.SQL_RESTAURAR
prepare restaurar as select set_config('statement_timeout', $1, true);
-- sql: relevo_comunidad.SQL_DESHACER
prepare deshacer as update public.lectura_caudal c set valor = null, estado = 's.d.' from unnest($1::text[],
  $2::text[], $3::date[], $4::text[]) as d (estacion, rio, fecha, hora) where c.origen = 'comunidad' and
  c.estacion = d.estacion and c.rio = d.rio and c.fecha = d.fecha and c.hora = d.hora and c.valor is not null;
-- sql: relevo_comunidad.SQL_SIN_DATO
prepare sin_dato as update public.lectura_caudal c set valor = null, estado = 's.d.' from unnest($1::text[],
  $2::text[]) as d (estacion, rio) where c.origen = 'comunidad' and c.estacion = d.estacion and coalesce(c.rio,
  '') = d.rio and c.fecha >= $3 and c.valor is not null and not exists (select 1 from public.lectura_caudal n
  where n.estacion = c.estacion and coalesce(n.rio, '') = d.rio and n.fecha >= $4 and (n.fecha, n.hora) >
  (c.fecha, c.hora));
-- sql: relevo_comunidad.SQL_MANDADAS
prepare mandadas as select fecha, count(*) from (select fecha, estacion, rio from privado.relevo_ana_voto where
  fecha between $1 and $2 and valor is not null group by fecha, estacion, rio having count(distinct red) >= $3) m
  group by fecha;
-- sql: relevo_comunidad.SQL_GUARDADAS
prepare guardadas as select distinct on (estacion, coalesce(rio, '')) estacion, coalesce(rio, ''), fecha, hora,
  origen from public.lectura_caudal where fecha >= $1 and valor is not null order by estacion, coalesce(rio, ''),
  fecha desc, hora desc;
-- sql: relevo_comunidad.SQL_NIVELES
prepare niveles as select referencia, nivel, detalle from public.alerta where tipo in ('caudal', 'nivel_bajo');
-- sql: relevo_comunidad.SQL_RECHAZOS
prepare rechazos as select motivo, count(*), count(*) filter (where minuto > now() - make_interval(mins => $1))
  from privado.relevo_ana_rechazo where minuto > now() - interval '1 day' group by motivo;
-- sql: relevo_comunidad.SQL_UMBRALES
prepare umbrales as select estacion, rio, fecha, count(distinct red), count(distinct red) filter (where hora >=
  date_trunc('hour', now() - make_interval(mins => $1))) from privado.relevo_ana_umbral where hora > now() -
  interval '1 day' group by estacion, rio, fecha;
-- sql: relevo_comunidad.SQL_PURGA_INUTILES
prepare purga_inutiles as delete from privado.relevo_ana_voto v using unnest($1::text[], $2::text[], $3::date[],
  $4::text[], $5::timestamptz[]) as c (estacion, rio, fecha, hora, desde) where v.fecha = c.fecha and v.estacion =
  c.estacion and v.rio = c.rio and v.hora < c.hora and v.visto <= c.desde + make_interval(mins => $6) and exists
  (select 1 from privado.relevo_ana_voto n where n.fecha = v.fecha and n.estacion = v.estacion and n.rio = v.rio
  and n.red = v.red and n.origen = v.origen and n.hora > v.hora);
-- sql: relevo_comunidad.SQL_PURGA_VOTOS
prepare purga_votos as delete from privado.relevo_ana_voto where fecha < $1 or recibido < now() -
  make_interval(days => $2);
-- sql: relevo_comunidad.SQL_PURGA_VISTAS
prepare purga_vistas as delete from privado.relevo_ana_vista where fecha < $1 or visto < now() -
  make_interval(days => $2);
-- sql: relevo_comunidad.SQL_PURGA_ENVIOS
prepare purga_envios as delete from privado.relevo_ana_envio where fecha < $1 or recibido < now() -
  make_interval(days => $2);
-- sql: relevo_comunidad.SQL_PURGA_SALES
prepare purga_sales as delete from privado.relevo_sal where fecha < $1;
-- sql: relevo_comunidad.SQL_PURGA_RECHAZOS
prepare purga_rechazos as delete from privado.relevo_ana_rechazo where minuto < now() - make_interval(days => $1);
-- sql: relevo_comunidad.SQL_PURGA_UMBRALES
prepare purga_umbrales as delete from privado.relevo_ana_umbral where hora < now() - make_interval(days => $1);
-- sql: relevo_comunidad.SQL_CUENTA
prepare cuenta as select votos, bytes, envios from privado.relevo_ana_cuenta where id = 1;
-- sql: guardar.SQL_CAUDAL_COMUNIDAD
prepare caudal_comunidad as insert into lectura_caudal
  (estacion,rio,departamento,provincia,fecha,hora,valor,unidad,umbral_alerta,umbral_emergencia,tendencia,estado,geom,origen)
  values ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12, ST_SetSRID(ST_MakePoint($13,$14),4326), 'comunidad') on
  conflict (estacion,rio,fecha,hora) do update set valor=excluded.valor, umbral_alerta=excluded.umbral_alerta,
  umbral_emergencia=excluded.umbral_emergencia, tendencia=excluded.tendencia, estado=excluded.estado,
  departamento=excluded.departamento where lectura_caudal.origen = 'comunidad' and (lectura_caudal.valor,
  lectura_caudal.umbral_alerta, lectura_caudal.umbral_emergencia, lectura_caudal.tendencia,
  lectura_caudal.estado, lectura_caudal.departamento) is distinct from (excluded.valor, excluded.umbral_alerta,
  excluded.umbral_emergencia, excluded.tendencia, excluded.estado, excluded.departamento);
-- sql: guardar.SQL_CAUDAL
prepare caudal as insert into lectura_caudal
  (estacion,rio,departamento,provincia,fecha,hora,valor,unidad,umbral_alerta,umbral_emergencia,tendencia,estado,geom)
  values ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12, ST_SetSRID(ST_MakePoint($13,$14),4326)) on conflict
  (estacion,rio,fecha,hora) do update set valor=excluded.valor, umbral_alerta=excluded.umbral_alerta,
  umbral_emergencia=excluded.umbral_emergencia, tendencia=excluded.tendencia, estado=excluded.estado,
  departamento=excluded.departamento, origen=excluded.origen where (lectura_caudal.valor,
  lectura_caudal.umbral_alerta, lectura_caudal.umbral_emergencia, lectura_caudal.tendencia,
  lectura_caudal.estado, lectura_caudal.departamento, lectura_caudal.origen) is distinct from (excluded.valor,
  excluded.umbral_alerta, excluded.umbral_emergencia, excluded.tendencia, excluded.estado,
  excluded.departamento, excluded.origen);
-- sql: guardar.SQL_BORRAR_ALERTAS_COMUNIDAD
prepare borrar_alertas_comunidad as delete from alerta where tipo = $1 and (referencia = any($2) or ($3 and ts <
  now() - make_interval(hours => $4) and referencia <> all($5)));
-- sql: guardar.SQL_FECHA_ULTIMA_LECTURA
prepare fecha_ultima_lectura as select distinct on (estacion, rio) estacion, rio, fecha, hora from
  lectura_caudal where fecha >= (now() at time zone 'America/Lima')::date - 1 and valor is not null and origen
  is null order by estacion, rio, fecha desc, hora desc;

create temp table r_hay (hay) as execute hay_tablas;
select prueba.ok('SQL_HAY_TABLAS: la migración está', (select bool_and(hay) from r_hay));
create temp table r_hay_origen (hay) as execute hay_origen;
select prueba.ok('SQL_HAY_ORIGEN: con la migración, lectura_caudal tiene origen', (select bool_and(hay) from r_hay_origen));
insert into public.latido (servicio, ts, resumen) values
  ('ingesta', now() - interval '30 minutes', '{"caudal": null, "fallas": ["ana:2026-12-22"]}'),
  ('ana', now() - interval '5 minutes', '{"caudal": 120, "fallas": [], "fuente": "comunidad"}'),
  ('ana_comunidad', now(), '{"sin_telefonos": false}');
create temp table r_latidos (servicio, ts, resumen, ahora) as execute latidos;
select prueba.igual('SQL_LATIDOS: la ingesta y el relevo, con la hora de la base',
                    (select string_agg(servicio || ':' || (resumen ->> 'caudal' is not null) || ':' || (ahora >= ts),
                                       ',' order by servicio) from r_latidos),
                    'ana:true:true,ingesta:false:true');

-- Un buzón conocido para ayer y hoy: los votos, vistos y envíos de arriba se borran (la cuenta los sigue).
delete from privado.relevo_ana_voto;
delete from privado.relevo_ana_vista;
delete from privado.relevo_ana_envio;
select prueba.igual('al borrar todo, la cuenta vuelve a cero',
                    (select array[votos, bytes, envios] from privado.relevo_ana_cuenta), array[0, 0, 0]::bigint[]);
select now() as t0 \gset
-- Ayer: las redes A, B, E y F mandan el reporte real; C y D inventan; G lo mandó hace 15 min sin votos
-- nuevos (un límite): lo que vio quedó como visto. Cada voto, con cuándo llegó y la última vez que su origen
-- lo mandó como lo más nuevo de su estación; cada envío, con sus filas.
--   Palmales 08:00: dos orígenes de la red A y uno de la B; A y B la volvieron a mandar hace minutos.
--   El Tigre 19:00 y 20:00: A y B; a las 20:00, C y D con otro valor (en disputa por el valor).
--   Enapu Perú 06:00 (A, B y E la mandaron antes de las 07:00; F, hace 230 min, todavía sin las 07:00),
--   07:00 (A, B y E) y 07:01, inventada por C y D: A y B siguen mandando el reporte con las 07:00 como la
--   más nueva (dos redes en contra, por omisión).
--   Biavo 18:00: una sola red, sin valor. Inventada: una estación que SIFEC no conoce.
-- Hoy, de madrugada: El Tigre 01:03, inventada por C y D, sin ninguna lectura real de hoy de El Tigre: A y
-- B mandaron el reporte de hoy con filas que calzaron (Palmales 00:00) y X e Y uno vacío ("[]"), pasado el
-- margen y sin El Tigre: las cuatro, en contra.
insert into privado.relevo_ana_voto (fecha, estacion, rio, hora, origen, red, valor, tendencia, recibido, visto)
select prueba.hoy() + v.dia, v.estacion, v.rio, v.hora, prueba.o(v.origen), prueba.b('red ' || v.red), v.valor,
       v.tendencia, :'t0'::timestamptz - make_interval(mins => v.hace),
       :'t0'::timestamptz - make_interval(mins => v.visto)
from (values (-1, 'Palmales', 'Zarumilla', '08:00', 'o1', 'A', 61.85, 'Descendente', 100, 5),
             (-1, 'Palmales', 'Zarumilla', '08:00', 'o2', 'A', 61.85, 'Descendente', 95, 95),
             (-1, 'Palmales', 'Zarumilla', '08:00', 'o3', 'B', 61.85, 'Descendente', 90, 3),
             (-1, 'El Tigre', 'Tumbes', '19:00', 'o1', 'A', 190.0, 'Descendente', 200, 200),
             (-1, 'El Tigre', 'Tumbes', '19:00', 'o3', 'B', 190.0, 'Descendente', 200, 200),
             (-1, 'El Tigre', 'Tumbes', '20:00', 'o1', 'A', 192.14, 'Descendente', 80, 5),
             (-1, 'El Tigre', 'Tumbes', '20:00', 'o2', 'A', 192.14, 'Descendente', 95, 95),
             (-1, 'El Tigre', 'Tumbes', '20:00', 'o3', 'B', 192.14, 'Descendente', 80, 3),
             (-1, 'El Tigre', 'Tumbes', '20:00', 'o4', 'C', 999.0, 'Descendente', 70, 70),
             (-1, 'El Tigre', 'Tumbes', '20:00', 'o5', 'D', 999.0, 'Descendente', 70, 70),
             (-1, 'Enapu Perú', 'Itaya', '06:00', 'o1', 'A', 114.5, 'Ascendente', 400, 400),
             (-1, 'Enapu Perú', 'Itaya', '06:00', 'o3', 'B', 114.5, 'Ascendente', 400, 350),
             (-1, 'Enapu Perú', 'Itaya', '06:00', 'o6', 'E', 114.5, 'Ascendente', 400, 310),
             (-1, 'Enapu Perú', 'Itaya', '06:00', 'o7', 'F', 114.5, 'Ascendente', 230, 230),
             (-1, 'Enapu Perú', 'Itaya', '07:00', 'o1', 'A', 114.79, 'Ascendente', 300, 5),
             (-1, 'Enapu Perú', 'Itaya', '07:00', 'o2', 'A', 114.79, 'Ascendente', 95, 95),
             (-1, 'Enapu Perú', 'Itaya', '07:00', 'o3', 'B', 114.79, 'Ascendente', 300, 3),
             (-1, 'Enapu Perú', 'Itaya', '07:00', 'o6', 'E', 114.79, 'Ascendente', 300, 180),
             (-1, 'Enapu Perú', 'Itaya', '07:01', 'o4', 'C', 1.0, 'Estable', 200, 70),
             (-1, 'Enapu Perú', 'Itaya', '07:01', 'o5', 'D', 1.0, 'Estable', 195, 70),
             (-1, 'Biavo', 'Biavo', '18:00', 'o1', 'A', null, 'Ascendente', 60, 5),
             (-1, 'Biavo', 'Biavo', '18:00', 'o2', 'A', null, 'Ascendente', 95, 95),
             (-1, 'Inventada', '', '06:00', 'o1', 'A', 5.0, null, 60, 5),
             (-1, 'Inventada', '', '06:00', 'o2', 'A', 5.0, null, 95, 95),
             (-1, 'Inventada', '', '06:00', 'o3', 'B', 5.0, null, 60, 3),
             (0, 'Palmales', 'Zarumilla', '00:00', 'h1', 'A hoy', 61.0, 'Estable', 10, 10),
             (0, 'Palmales', 'Zarumilla', '00:00', 'h3', 'B hoy', 61.0, 'Estable', 10, 10),
             (0, 'El Tigre', 'Tumbes', '01:03', 'h4', 'C hoy', 999.0, 'Ascendente', 100, 100),
             (0, 'El Tigre', 'Tumbes', '01:03', 'h5', 'D hoy', 999.0, 'Ascendente', 95, 95))
     as v (dia, estacion, rio, hora, origen, red, valor, tendencia, hace, visto);
-- Los envíos de cada origen (filas, votos nuevos, descartadas): con filas que calzaron, un "[]" (de hoy, de una
-- red que también mandó el de ayer, con_ayer, o de una que no) o ninguna fila que calzara.
insert into privado.relevo_ana_envio (recibido, fecha, origen, red, con_ayer, filas, votos_nuevos, descartadas)
select :'t0'::timestamptz - make_interval(mins => e.hace), prueba.hoy() + e.dia, prueba.o(e.origen),
       prueba.b('red ' || e.red), e.con_ayer, e.filas, e.nuevos, e.descartadas
from (values (-1, 'o1', 'A', false, 7, 2, 0, 400), (-1, 'o1', 'A', false, 7, 1, 0, 300),
             (-1, 'o1', 'A', false, 7, 1, 0, 200), (-1, 'o1', 'A', false, 7, 1, 0, 100),
             (-1, 'o1', 'A', false, 7, 1, 0, 80), (-1, 'o1', 'A', false, 7, 2, 0, 60),
             (-1, 'o1', 'A', false, 7, 0, 0, 5), (-1, 'o1', 'A', false, 0, 0, 0, 1),
             (-1, 'o2', 'A', false, 5, 5, 0, 95),
             (-1, 'o3', 'B', false, 7, 1, 0, 400), (-1, 'o3', 'B', false, 7, 0, 0, 350),
             (-1, 'o3', 'B', false, 7, 1, 0, 300), (-1, 'o3', 'B', false, 7, 1, 0, 200),
             (-1, 'o3', 'B', false, 7, 1, 0, 90), (-1, 'o3', 'B', false, 7, 1, 0, 80),
             (-1, 'o3', 'B', false, 7, 1, 0, 60), (-1, 'o3', 'B', false, 7, 0, 0, 3),
             (-1, 'o3', 'B', false, 5, 0, 5, 2),
             (-1, 'o4', 'C', false, 3, 2, 0, 200), (-1, 'o4', 'C', false, 3, 1, 0, 70),
             (-1, 'o5', 'D', false, 3, 2, 0, 195), (-1, 'o5', 'D', false, 3, 1, 0, 70),
             (-1, 'o6', 'E', false, 7, 1, 0, 400), (-1, 'o6', 'E', false, 7, 0, 0, 310),
             (-1, 'o6', 'E', false, 7, 1, 0, 300), (-1, 'o6', 'E', false, 7, 0, 0, 180),
             (-1, 'o7', 'F', false, 7, 1, 0, 230),
             (-1, 'o8', 'G', false, 7, 0, 0, 15),
             (0, 'h1', 'A hoy', true, 0, 0, 0, 30), (0, 'h1', 'A hoy', false, 5, 1, 0, 10),
             (0, 'h3', 'B hoy', false, 5, 1, 0, 10),
             (0, 'h4', 'C hoy', false, 1, 1, 0, 100), (0, 'h5', 'D hoy', false, 1, 1, 0, 95),
             (0, 'h9', 'X hoy', false, 0, 0, 0, 20), (0, 'h8', 'Y hoy', false, 0, 0, 0, 15),
             (-2, 'o4', 'C', false, 3, 3, 0, 10))
     as e (dia, origen, red, con_ayer, filas, nuevos, descartadas, hace);
-- Lo que G vio de ayer sin votarlo: de cada estación, su hora más nueva, hace 15 min.
insert into privado.relevo_ana_vista (fecha, estacion, rio, red, origen, hora, visto)
select prueba.hoy() - 1, s.estacion, s.rio, prueba.b('red G'), prueba.o('o8'), s.hora,
       :'t0'::timestamptz - interval '15 minutes'
from (values ('Palmales', 'Zarumilla', '08:00'), ('El Tigre', 'Tumbes', '20:00'), ('Enapu Perú', 'Itaya', '07:00'),
             ('Biavo', 'Biavo', '18:00')) as s (estacion, rio, hora);
select prueba.ok('la cuenta sigue a los votos, vistos y envíos insertados',
                 (select c.votos = 29 and c.bytes = prueba.bytes() and c.envios = 36 from privado.relevo_ana_cuenta c));

create temp table r_formas (fecha, estacion, rio, hora, valor, tendencia, redes, confirmada_en, edad, contra, contra_ya,
                            pendientes, conocida, lat, lon, umbral_alerta, umbral_emergencia, departamento, provincia,
                            unidad)
  as execute formas(prueba.hoy() - 1, prueba.hoy(), 8, prueba.hoy() - 1, prueba.hoy(), 2, 60, 60, 60, 120);
select prueba.igual('SQL_FORMAS: una fila por lectura y forma',
                    (select count(*) from r_formas), 11::bigint);
select prueba.igual('SQL_FORMAS: dos orígenes de la misma red cuentan una; confirmada con la segunda red; su edad; '
                    'en contra en el acto, C y D (mandaron el reporte después sin ella); G la vio sin votarla: no está '
                    'en contra, pero sí entre las que no la votaron (pendientes, con C, D y E)',
                    (select row(redes, confirmada_en = :'t0'::timestamptz - interval '90 minutes',
                                floor(extract(epoch from edad) / 60), contra, contra_ya, pendientes, conocida, lat, lon,
                                umbral_alerta, umbral_emergencia, departamento, provincia, unidad)::text
                       from r_formas where estacion = 'Palmales' and fecha = prueba.hoy() - 1),
                    '(2,t,90,0,2,4,t,-3.652913,-80.187063,600,800,Tumbes,Zarumilla,m³/s)');
select prueba.igual('SQL_FORMAS: El Tigre, dos formas a las 20:00 (en disputa por el valor, sin redes en contra) y '
                    'la de las 19:00, respaldada por las 20:00 de las mismas redes (E, que no tiene El Tigre, en '
                    'contra en el acto)',
                    (select string_agg(hora || ' ' || valor || ':' || redes || ':' || contra || ':' || contra_ya || ':'
                                       || pendientes, ',' order by hora, valor)
                       from r_formas where estacion = 'El Tigre' and fecha = prueba.hoy() - 1),
                    '19:00 190:2:0:1:5,20:00 192.14:2:0:0:4,20:00 999:2:0:0:4');
select prueba.igual('SQL_FORMAS: la hora inventada, con tres redes en contra (mandaron el reporte sin ella, también '
                    'G, que vio la anterior); la anterior, con la red que todavía no la tenía; la vieja, sin nadie en '
                    'contra',
                    (select string_agg(hora || ':' || redes || ':' || contra || ':' || contra_ya || ':' || pendientes
                                       || ':' || extract(epoch from :'t0'::timestamptz - confirmada_en)::int / 60, ','
                                       order by hora)
                       from r_formas where estacion = 'Enapu Perú'),
                    '06:00:4:0:0:3:400,07:00:3:1:1:4:300,07:01:2:3:4:5:195');
select prueba.igual('SQL_FORMAS: una sola red, sin confirmar; una estación desconocida, sin sus datos',
                    (select string_agg(estacion || ':' || redes || ':'
                                       || coalesce((extract(epoch from :'t0'::timestamptz - confirmada_en)::int / 60)::text,
                                                   'null')
                                       || ':' || contra || ':' || contra_ya || ':' || pendientes || ':' || conocida || ':'
                                       || coalesce(departamento, 'null'), ','
                                       order by estacion)
                       from r_formas where estacion in ('Biavo', 'Inventada')),
                    'Biavo:1:null:0:0:0:true:San Martin,Inventada:2:60:0:1:4:false:null');
select prueba.igual('SQL_FORMAS: hoy de madrugada, la hora inventada de una estación sin lecturas de hoy tiene en '
                    'contra a las cuatro redes que mandaron el reporte de hoy sin ella (dos con filas y dos vacíos)',
                    (select string_agg(estacion || ' ' || hora || ':' || redes || ':' || contra || ':' || contra_ya || ':'
                                       || pendientes, ',' order by estacion)
                       from r_formas where fecha = prueba.hoy()),
                    'El Tigre 01:03:2:4:4:4,Palmales 00:00:2:0:0:4');

-- De cada fecha y red cuentan solo sus 8 orígenes más recientes (relevo_comunidad.ORIGENES_POR_RED): ocho
-- orígenes más de la red G mandaron el reporte de ayer hace 1 min y vieron la 07:01 inventada de Enapu Perú.
-- Tapan a o8, que la contradecía: G ya no está en contra (lo que queda: quien tiene 8 orígenes en una red tapa
-- a los honestos de esa red). Con el tope en 9, o8 vuelve a contar.
insert into privado.relevo_ana_envio (recibido, fecha, origen, red, version, filas, votos_nuevos, descartadas)
select :'t0'::timestamptz - interval '1 minute', prueba.hoy() - 1, prueba.o('tope ' || i), prueba.b('red G'), 'tope',
       7, 0, 0
  from generate_series(1, 8) i;
insert into privado.relevo_ana_vista (fecha, estacion, rio, red, origen, hora, visto)
select prueba.hoy() - 1, 'Enapu Perú', 'Itaya', prueba.b('red G'), prueba.o('tope ' || i), '07:01',
       :'t0'::timestamptz - interval '1 minute'
  from generate_series(1, 8) i;
create temp table r_tope (fecha, estacion, rio, hora, valor, tendencia, redes, confirmada_en, edad, contra, contra_ya,
                          pendientes, conocida, lat, lon, umbral_alerta, umbral_emergencia, departamento, provincia,
                          unidad)
  as execute formas(prueba.hoy() - 1, prueba.hoy(), 8, prueba.hoy() - 1, prueba.hoy(), 2, 60, 60, 60, 120);
create temp table r_tope9 (fecha, estacion, rio, hora, valor, tendencia, redes, confirmada_en, edad, contra, contra_ya,
                           pendientes, conocida, lat, lon, umbral_alerta, umbral_emergencia, departamento, provincia,
                           unidad)
  as execute formas(prueba.hoy() - 1, prueba.hoy(), 9, prueba.hoy() - 1, prueba.hoy(), 2, 60, 60, 60, 120);
select prueba.igual('SQL_FORMAS: de cada red, sus 8 orígenes más recientes (con 9, también o8)',
                    (select string_agg(contra || ':' || contra_ya || ':' || pendientes, ' ')
                       from (select * from r_tope union all select * from r_tope9) x
                      where estacion = 'Enapu Perú' and hora = '07:01'),
                    '2:3:5 3:4:5');
delete from privado.relevo_ana_envio where version = 'tope';
delete from privado.relevo_ana_vista where red = prueba.b('red G') and hora = '07:01';
select prueba.ok('sin los ocho orígenes, la cuenta vuelve a la de antes',
                 (select c.votos = 29 and c.bytes = prueba.bytes() and c.envios = 36 from privado.relevo_ana_cuenta c));

create temp table r_envios (fecha, envios, ultimo, vacio, sin_calzar, ahora)
  as execute envios(prueba.hoy() - 1, prueba.hoy());
select prueba.igual('SQL_ENVIOS: por fecha y red, el último con filas que calzaron, el último "[]" de hoy de una red '
                    'que también mandó el de ayer y el último sin ninguna fila que calzara',
                    (select string_agg((fecha - prueba.hoy()) || ':' || envios || ':'
                                       || coalesce((extract(epoch from :'t0'::timestamptz - ultimo)::int / 60)::text, 'null')
                                       || ':'
                                       || coalesce((extract(epoch from :'t0'::timestamptz - vacio)::int / 60)::text, 'null')
                                       || ':'
                                       || coalesce((extract(epoch from :'t0'::timestamptz - sin_calzar)::int / 60)::text,
                                                   'null'),
                                       ',' order by fecha, envios, ultimo nulls last)
                       from r_envios),
                    '-1:1:230:null:null,-1:1:15:null:null,-1:2:70:null:null,-1:2:70:null:null,-1:4:180:null:null,'
                    '-1:9:5:null:null,-1:9:3:null:2,0:1:100:null:null,0:1:95:null:null,0:1:10:null:null,'
                    '0:1:null:null:null,0:1:null:null:null,0:2:10:30:null');
create temp table r_mandadas (fecha, estaciones) as execute mandadas(prueba.hoy() - 1, prueba.hoy(), 2);
select prueba.igual('SQL_MANDADAS: las estaciones con dato de dos redes o más, por fecha',
                    (select string_agg((fecha - prueba.hoy()) || ':' || estaciones, ',' order by fecha) from r_mandadas),
                    '-1:4,0:2');

-- lecturas del relevo comunitario y de ANA directo
execute caudal_comunidad('Enapu Perú', 'Itaya', 'Loreto', 'Maynas', prueba.hoy() - 1, '07:01', 1.0, 'm.s.n.m',
                         116.5, 117, 'Estable', 'normal', -73.23694, -3.72722);
insert into public.lectura_caudal (estacion, rio, departamento, provincia, fecha, hora, valor, unidad, umbral_alerta,
                                   umbral_emergencia, tendencia, estado, geom)
values ('Palmales', 'Zarumilla', 'Tumbes', 'Zarumilla', prueba.hoy() - 1, '08:00', 61.85, 'm³/s', 600, 800,
        'Descendente', 'normal', point(-80.187063, -3.652913));
execute caudal_comunidad('Palmales', 'Zarumilla', 'Tumbes', 'Zarumilla', prueba.hoy() - 1, '08:00', 640.0, 'm³/s',
                         600, 800, 'Ascendente', 'alerta', -80.187063, -3.652913);
select prueba.igual('SQL_CAUDAL_COMUNIDAD: con origen comunidad, y no pisa una de ANA directo',
                    (select string_agg(estacion || ' ' || valor || ' ' || coalesce(origen, 'ana'), ', ' order by estacion)
                       from public.lectura_caudal where fecha = prueba.hoy() - 1 and ts_captura >= :'t0'),
                    'Enapu Perú 1 comunidad, Palmales 61.85 ana');
execute caudal_comunidad('Enapu Perú', 'Itaya', 'Loreto', 'Maynas', prueba.hoy() - 1, '07:01', 2.0, 'm.s.n.m',
                         116.5, 117, 'Estable', 'normal', -73.23694, -3.72722);
select prueba.igual('SQL_CAUDAL_COMUNIDAD: corrige la suya; caudal_actual dice de dónde vino',
                    (select valor || ' ' || origen || ' ' || lat || ' ' || lon from public.caudal_actual
                      where estacion = 'Enapu Perú'),
                    '2 comunidad -3.72722 -73.23694');
execute caudal_comunidad('El Tigre', 'Tumbes', 'Tumbes', 'Tumbes', prueba.hoy() - 1, '21:00', 200.0, 'm³/s', 700, 1000,
                         'Descendente', 'normal', -80.4568, -3.7688);
execute caudal('El Tigre', 'Tumbes', 'Tumbes', 'Tumbes', prueba.hoy() - 1, '21:00', 200.0, 'm³/s', 700, 1000,
               'Descendente', 'normal', -80.4568, -3.7688);
select prueba.igual('SQL_CAUDAL: ANA directo se queda con la lectura del relevo comunitario (origen null), aunque '
                    'traiga los mismos números',
                    (select valor || ' ' || coalesce(origen, 'ana') from public.lectura_caudal
                      where estacion = 'El Tigre' and fecha = prueba.hoy() - 1 and hora = '21:00'),
                    '200 ana');
execute deshacer(array['Enapu Perú', 'Palmales', 'El Tigre'], array['Itaya', 'Zarumilla', 'Tumbes'],
                 array[prueba.hoy() - 1, prueba.hoy() - 1, prueba.hoy() - 1], array['07:01', '08:00', '21:00']);
select prueba.igual('SQL_DESHACER: la del relevo comunitario queda sin valor; las de ANA directo no se tocan',
                    (select string_agg(estacion || ' ' || coalesce(valor::text, 'null') || ' ' || estado, ', '
                                       order by estacion)
                       from public.lectura_caudal where fecha = prueba.hoy() - 1 and ts_captura >= :'t0'),
                    'El Tigre 200 normal, Enapu Perú null s.d., Palmales 61.85 normal');

-- ana_estacion al día solo con ANA directo
insert into public.lectura_caudal (estacion, rio, departamento, provincia, fecha, hora, valor, unidad, umbral_alerta,
                                   umbral_emergencia, tendencia, estado, geom)
values ('Palmales', 'Zarumilla', 'Tumbes', 'Zarumilla', prueba.hoy(), '06:00', 62.0, 'm³/s', 650, 850,
        'Ascendente', 'normal', point(-80.187063, -3.652913));
execute caudal_comunidad('El Tigre', 'Tumbes', 'Lima', 'Inventada', prueba.hoy(), '06:00', 1.0, 'litros', 1, 2,
                         'Estable', 'normal', -77.0, -12.0);
execute estaciones(prueba.hoy() - 1);
select prueba.igual('SQL_ESTACIONES: los umbrales nuevos de ANA directo; las del relevo comunitario no cambian nada',
                    (select string_agg(estacion || ' ' || umbral_alerta || '/' || umbral_emergencia || ' '
                                       || departamento || ' ' || unidad, ', ' order by estacion)
                       from privado.ana_estacion where estacion in ('Palmales', 'El Tigre')),
                    'El Tigre 700/1000 Tumbes m³/s, Palmales 650/850 Tumbes m³/s');

-- la última lectura guardada de cada estación: una más nueva sin valor de ANA directo y una más nueva del relevo
-- comunitario (una hora tardía, como la que se inventa)
insert into public.lectura_caudal (estacion, rio, departamento, provincia, fecha, hora, valor, unidad, umbral_alerta,
                                   umbral_emergencia, tendencia, estado, geom)
values ('Palmales', 'Zarumilla', 'Tumbes', 'Zarumilla', prueba.hoy(), '07:00', null, 'm³/s', 650, 850, null, 's.d.',
        point(-80.187063, -3.652913));
execute caudal_comunidad('Palmales', 'Zarumilla', 'Tumbes', 'Zarumilla', prueba.hoy(), '23:00', 70.0, 'm³/s', 650, 850,
                         'Ascendente', 'normal', -80.187063, -3.652913);
create temp table r_ultimas (estacion, rio, fecha, hora) as execute fecha_ultima_lectura;
select prueba.igual('SQL_FECHA_ULTIMA_LECTURA: la última de ANA directo con valor (ni una sin valor ni una del '
                    'relevo comunitario, aunque sean más nuevas)',
                    (select string_agg(estacion || ' ' || (fecha - prueba.hoy()) || ' ' || hora, ', ' order by estacion)
                       from r_ultimas where estacion in ('El Tigre', 'Enapu Perú', 'Palmales')),
                    'El Tigre -1 21:00, Palmales 0 06:00');
create temp table r_guardadas (estacion, rio, fecha, hora, origen) as execute guardadas(prueba.hoy() - 1);
select prueba.igual('SQL_GUARDADAS: la última con valor de cada estación, de cualquier origen, y de dónde vino',
                    (select string_agg(estacion || ' ' || (fecha - prueba.hoy()) || ' ' || hora || ' '
                                       || coalesce(origen, 'ana'), ', ' order by estacion)
                       from r_guardadas where estacion in ('El Tigre', 'Enapu Perú', 'Palmales')),
                    'El Tigre 0 06:00 comunidad, Palmales 0 23:00 comunidad');

-- una estación con otros umbrales queda sin dato: su lectura más nueva desde ayer, solo si es del relevo
-- comunitario y tiene valor (Biavo: la más nueva es de ANA directo; la suya, más vieja, no se toca)
execute caudal_comunidad('Biavo', 'Biavo', 'San Martin', 'Bellavista', prueba.hoy() - 1, '20:00', 3.5, 'm', null,
                         null, 'Ascendente', 'normal', -76.4777, -7.2549);
insert into public.lectura_caudal (estacion, rio, departamento, provincia, fecha, hora, valor, unidad, umbral_alerta,
                                   umbral_emergencia, tendencia, estado, geom)
values ('Biavo', 'Biavo', 'San Martin', 'Bellavista', prueba.hoy(), '05:00', 1.4, 'm', null, null, 'Ascendente',
        'normal', point(-76.4777, -7.2549));
execute sin_dato(array['Palmales', 'El Tigre', 'Enapu Perú', 'Biavo'], array['Zarumilla', 'Tumbes', 'Itaya', 'Biavo'],
                 prueba.hoy() - 1, prueba.hoy() - 1);
select prueba.igual('SQL_SIN_DATO: la más nueva de cada una, si es del relevo comunitario y tiene valor; las de ANA '
                    'directo y las más viejas no se tocan',
                    (select string_agg(estacion || ' ' || (fecha - prueba.hoy()) || ' ' || hora || ' '
                                       || coalesce(valor::text, 'null') || ' ' || estado || ' ' || coalesce(origen, 'ana'),
                                       ', ' order by estacion, fecha, hora)
                       from public.lectura_caudal
                      where estacion in ('Palmales', 'El Tigre', 'Enapu Perú', 'Biavo') and fecha >= prueba.hoy() - 1),
                    'Biavo -1 20:00 3.5 normal comunidad, Biavo 0 05:00 1.4 normal ana, '
                    'El Tigre -1 21:00 200 normal ana, El Tigre 0 06:00 null s.d. comunidad, '
                    'Enapu Perú -1 07:01 null s.d. comunidad, '
                    'Palmales -1 08:00 61.85 normal ana, Palmales 0 06:00 62 normal ana, Palmales 0 07:00 null s.d. ana, '
                    'Palmales 0 23:00 null s.d. comunidad');

-- las alertas de los ríos
insert into public.alerta (tipo, referencia, nivel, ts) values
  ('caudal', 'Pucallpa (Ucayali)', 'emergencia', now() - interval '1 hour'),
  ('caudal', 'Palmales (Zarumilla)', 'alerta', now() - interval '8 hours'),
  ('caudal', 'El Tigre (Tumbes)', 'alerta', now() - interval '8 hours'),
  ('caudal', 'Biavo (Biavo)', 'aviso', now() - interval '1 hour'),
  ('nivel_bajo', 'Bellavista (Napo)', 'emergencia', now() - interval '8 hours'),
  ('aviso', 'SENAMHI aviso 1', 'alerta', now() - interval '1 hour');
create temp table r_niveles (referencia, nivel, detalle) as execute niveles;
select prueba.igual('SQL_NIVELES: el nivel de cada alerta de río (crecida o vaciante)',
                    (select string_agg(referencia || ':' || nivel, ',' order by referencia) from r_niveles),
                    'Bellavista (Napo):emergencia,Biavo (Biavo):aviso,El Tigre (Tumbes):alerta,'
                    'Palmales (Zarumilla):alerta,Pucallpa (Ucayali):emergencia');
execute borrar_alertas_comunidad('caudal', array['Pucallpa (Ucayali)'], true, 6, array['El Tigre (Tumbes)']);
execute borrar_alertas_comunidad('nivel_bajo', array[]::text[], false, 6, array[]::text[]);
select prueba.igual('SQL_BORRAR_ALERTAS_COMUNIDAD: las re-evaluadas y las vencidas, salvo las que esperan; sin '
                    'vencidas, ninguna por vieja',
                    (select string_agg(tipo || ' ' || referencia, ', ' order by tipo, referencia) from public.alerta),
                    'aviso SENAMHI aviso 1, caudal Biavo (Biavo), caudal El Tigre (Tumbes), nivel_bajo Bellavista (Napo)');
execute borrar_alertas_comunidad('nivel_bajo', array[]::text[], true, 6, array[]::text[]);
select prueba.igual('SQL_BORRAR_ALERTAS_COMUNIDAD: con vencidas, la vieja se va',
                    (select count(*) from public.alerta where tipo = 'nivel_bajo'), 0::bigint);

-- los rechazos y los umbrales distintos que dejó la RPC, para el latido y los avisos
insert into privado.relevo_ana_rechazo (minuto, motivo)
values (date_trunc('minute', now() - interval '3 days'), 'fuera_del_peru'),
       (date_trunc('minute', now() - interval '5 hours'), 'lleno');
create temp table r_rechazos (motivo, total, recientes) as execute rechazos(120);
select prueba.igual('SQL_RECHAZOS: los motivos de las últimas 24 h',
                    (select string_agg(motivo, ',' order by motivo) from r_rechazos),
                    'fecha,fila,formato,fuera_del_peru,limite,limite_global,limite_red,lleno,tamano');
select prueba.ok('SQL_RECHAZOS: las marcas de las últimas 24 h y las de la ventana de hoy, aparte',
                 (select bool_and(case motivo
                                    when 'lleno' then total = prueba.rechazos(motivo) and recientes = total - 1
                                    when 'fuera_del_peru' then total = prueba.rechazos(motivo) - 1 and recientes = total
                                    else total = prueba.rechazos(motivo) and recientes = total end)
                    from r_rechazos));
insert into privado.relevo_ana_umbral (hora, fecha, estacion, rio, red)
values (date_trunc('hour', now() - interval '3 hours'), prueba.hoy() - 1, 'Bellavista', 'Napo', prueba.b('red otra')),
       (date_trunc('hour', now() - interval '3 days'), prueba.hoy() - 1, 'Biavo', 'Biavo', prueba.b('red vieja'));
create temp table r_umbrales (estacion, rio, fecha, redes, recientes) as execute umbrales(120);
select prueba.igual('SQL_UMBRALES: las redes que mandaron otros umbrales de cada estación, en 24 h y en la ventana',
                    (select string_agg(estacion || ':' || (fecha - prueba.hoy()) || ':' || redes || ':' || recientes, ','
                                       order by estacion) from r_umbrales),
                    'Amaru Mayu:-1:2:2,Bellavista:-1:2:1,Biavo:-1:1:1,Enapu Perú:-1:1:1');

-- la purga: los votos de horas anteriores a una lectura madura (el worker solo pasa las maduras), salvo el más
-- nuevo de cada origen (H solo mandó las 06:00: es lo que vio de Enapu Perú)
insert into privado.relevo_ana_voto (fecha, estacion, rio, hora, origen, red, valor, tendencia, recibido, visto)
values (prueba.hoy() - 1, 'Enapu Perú', 'Itaya', '06:00', prueba.o('o9'), prueba.b('red H'), 114.5, 'Ascendente',
        :'t0'::timestamptz - interval '400 minutes', :'t0'::timestamptz - interval '400 minutes');
execute purga_inutiles(array['Enapu Perú'], array['Itaya'], array[prueba.hoy() - 1], array['07:00'],
                       array[:'t0'::timestamptz - interval '300 minutes'], 60);
select prueba.igual('SQL_PURGA_INUTILES: de las horas anteriores se van los votos vistos antes del margen de los '
                    'orígenes que votaron una hora más nueva (quedan el de la red que la mandó después y el de H)',
                    (select string_agg(hora || case when hora < '07:00' then '/' || (red = prueba.b('red F')) else '' end,
                                       ',' order by hora, red = prueba.b('red F'))
                       from privado.relevo_ana_voto where estacion = 'Enapu Perú' and fecha = prueba.hoy() - 1),
                    '06:00/false,06:00/true,07:00,07:00,07:00,07:00,07:01,07:01');
insert into privado.relevo_ana_voto (fecha, estacion, rio, hora, origen, red, valor, recibido, visto)
values (prueba.hoy() - 2, 'Palmales', 'Zarumilla', '08:00', prueba.o('o1'), prueba.b('red A'), 1, now(), now()),
       (prueba.hoy() - 1, 'Palmales', 'Zarumilla', '07:00', prueba.o('o9'), prueba.b('red A'), 1,
        now() - interval '3 days', now());
insert into privado.relevo_ana_vista (fecha, estacion, rio, red, origen, hora, visto)
values (prueba.hoy() - 2, 'Palmales', 'Zarumilla', prueba.b('red A'), prueba.o('o1'), '08:00', now()),
       (prueba.hoy() - 1, 'El Tigre', 'Tumbes', prueba.b('red A'), prueba.o('o9'), '20:00', now() - interval '3 days');
insert into privado.relevo_sal (fecha, sal) values (prueba.hoy() - 3, extensions.gen_random_bytes(32));
select count(*) as votos_antes from privado.relevo_ana_voto \gset
select count(*) as vistas_antes from privado.relevo_ana_vista \gset
select count(*) as envios_antes from privado.relevo_ana_envio \gset
execute purga_votos(prueba.hoy() - 1, 2);
execute purga_vistas(prueba.hoy() - 1, 2);
execute purga_envios(prueba.hoy() - 1, 2);
execute purga_sales(prueba.hoy() - 1);
execute purga_rechazos(2);
execute purga_umbrales(2);
select prueba.igual('SQL_PURGA_VOTOS: los de antes de ayer y los recibidos hace más de 2 días',
                    :votos_antes::bigint - (select count(*) from privado.relevo_ana_voto), 2::bigint);
select prueba.igual('SQL_PURGA_VISTAS: lo visto de antes de ayer y lo de hace más de 2 días (queda lo de G)',
                    (:vistas_antes::bigint - (select count(*) from privado.relevo_ana_vista)) || ' '
                    || (select string_agg(estacion, ',' order by estacion) from privado.relevo_ana_vista),
                    '2 Biavo,El Tigre,Enapu Perú,Palmales');
select prueba.igual('SQL_PURGA_ENVIOS: el de antes de ayer',
                    :envios_antes::bigint - (select count(*) from privado.relevo_ana_envio), 1::bigint);
select prueba.igual('SQL_PURGA_SALES: solo quedan las de ayer y hoy',
                    (select string_agg((fecha - prueba.hoy())::text, ',' order by fecha) from privado.relevo_sal),
                    '-1,0');
select prueba.igual('SQL_PURGA_RECHAZOS: las marcas de hace más de 2 días',
                    (select count(*) from privado.relevo_ana_rechazo where minuto < now() - interval '2 days'),
                    0::bigint);
select prueba.igual('SQL_PURGA_UMBRALES: las marcas de hace más de 2 días',
                    (select count(*) from privado.relevo_ana_umbral where hora < now() - interval '2 days'), 0::bigint);
create temp table r_cuenta (votos, bytes, envios) as execute cuenta;
select prueba.ok('SQL_CUENTA: después de la purga, los votos, bytes y envíos de las tablas',
                 (select c.votos = (select count(*) from privado.relevo_ana_voto) and c.bytes = prueba.bytes()
                         and c.envios = (select count(*) from privado.relevo_ana_envio)
                    from r_cuenta c));

-- Con el buzón lleno, los envíos honestos se guardan sin sus votos y contradicen lo más nuevo: dos redes de quien
-- inventa (P y Q) confirmaron hace 120 min un El Tigre de ayer a las 20:30 que ANA no publicó (1.00) y el buzón
-- está en su techo de bytes. Dos teléfonos de otras dos redes mandan el reporte real de ayer (El Tigre a las
-- 20:00), con horas nuevas para ellos: la RPC responde lleno y no guarda sus votos ni lo visto, pero sí sus
-- envíos, y SQL_FORMAS los cuenta en contra de la 20:30 (pasado el margen): queda en disputa. Antes, la RPC los
-- rechazaba sin guardar el envío, nadie la contradecía y maduraba. (Palmales ya tiene otros umbrales, de la
-- prueba de SQL_ESTACIONES: sus filas reales ya no calzan.)
delete from privado.relevo_ana_voto;
delete from privado.relevo_ana_vista;
delete from privado.relevo_ana_envio;
select now() as t_lleno \gset
insert into privado.relevo_ana_voto (fecha, estacion, rio, hora, origen, red, valor, tendencia, recibido, visto)
select prueba.hoy() - 1, 'El Tigre', 'Tumbes', '20:30', prueba.o('lleno ' || v.r), prueba.b('red lleno ' || v.r),
       1.0, 'Estable', :'t_lleno'::timestamptz - make_interval(mins => v.m),
       :'t_lleno'::timestamptz - make_interval(mins => v.m)
  from (values ('P', 125), ('Q', 120)) as v (r, m);
insert into privado.relevo_ana_envio (recibido, fecha, origen, red, filas, votos_nuevos, descartadas)
select :'t_lleno'::timestamptz - make_interval(mins => v.m), prueba.hoy() - 1, prueba.o('lleno ' || v.r),
       prueba.b('red lleno ' || v.r), 1, 1, 0
  from (values ('P', 125), ('Q', 120)) as v (r, m);
update privado.relevo_ana_cuenta set bytes = 32 * 1024 * 1024;
set role anon;
select prueba.igual('lleno: un teléfono honesto manda el reporte real de ayer',
                    prueba.llamar(prueba.cab('PE', '198.18.0.70'), prueba.hoy() - 1, prueba.filas('el_tigre', 'biavo')),
                    '{"ok": false, "motivo": "lleno"}');
select prueba.igual('lleno: otro, de otra red',
                    prueba.llamar(prueba.cab('PE', '198.19.0.70'), prueba.hoy() - 1, prueba.filas('el_tigre')),
                    '{"ok": false, "motivo": "lleno"}');
reset role;
select prueba.igual('lleno: sus envíos se guardan (con las filas que calzaron), sin votos ni vistos',
                    (select string_agg(row(filas, votos_nuevos, descartadas)::text, ',' order by filas)
                       from privado.relevo_ana_envio where red <> all (array[prueba.b('red lleno P'),
                                                                            prueba.b('red lleno Q')]))
                    || ' ' || (select count(*) from privado.relevo_ana_voto)
                    || ' ' || (select count(*) from privado.relevo_ana_vista),
                    '(1,0,0),(2,0,0) 2 0');
create temp table r_lleno (fecha, estacion, rio, hora, valor, tendencia, redes, confirmada_en, edad, contra,
                           contra_ya, pendientes, conocida, lat, lon, umbral_alerta, umbral_emergencia, departamento,
                           provincia, unidad)
  as execute formas(prueba.hoy() - 1, prueba.hoy(), 8, prueba.hoy() - 1, prueba.hoy(), 2, 60, 60, 60, 120);
select prueba.igual('lleno: los envíos honestos, sin sus votos, dejan en disputa la 20:30 inventada (dos redes en '
                    'contra pasado el margen)',
                    (select string_agg(hora || ':' || redes || ':' || contra || ':' || contra_ya, ',')
                       from r_lleno where estacion = 'El Tigre'),
                    '20:30:2:2:2');
update privado.relevo_ana_cuenta set bytes = prueba.bytes();
delete from privado.relevo_ana_voto;
delete from privado.relevo_ana_envio;
select prueba.igual('lleno: borrado lo de la prueba, la cuenta vuelve a cero',
                    (select array[votos, bytes, envios] from privado.relevo_ana_cuenta), array[0, 0, 0]::bigint[]);

-- El tope de SQL_FORMAS, solo para esa sentencia y dentro de un savepoint, como en la tarea: SQL_LIMITE anota
-- el de antes y pone el suyo; si SQL_FORMAS se corta, volver al savepoint deshace también el tope; si no,
-- SQL_RESTAURAR vuelve al de antes.
begin;
savepoint formas;
execute limite('60s') \gset lim_
select current_setting('statement_timeout') as tope_dentro \gset
rollback to savepoint formas;
select current_setting('statement_timeout') as tope_vuelto \gset
execute limite('60s') \gset
execute restaurar(:'lim_t') \gset res_
select current_setting('statement_timeout') as tope_restaurado \gset
commit;
select prueba.igual('SQL_LIMITE: anota el tope de antes y pone el de SQL_FORMAS (solo en la transacción)',
                    :'lim_t' || ' ' || :'lim_set_config' || ' ' || :'tope_dentro', '0 1min 1min');
select prueba.igual('SQL_LIMITE y SQL_RESTAURAR: volver al savepoint deshace el tope; restaurar vuelve al de antes',
                    :'tope_vuelto' || ' ' || :'tope_restaurado' || ' ' || current_setting('statement_timeout'), '0 0 0');

-- Un buzón grande, como el de un día con muchos teléfonos: 60 estaciones de ayer y hoy, cada hora, con 33
-- orígenes de dos redes que mandan valores distintos (190 080 votos, 95 040 formas), y cuatro redes con 256
-- orígenes cada una (una IPv6 que cambia de /64, o quien los junta) que mandan "[]" de ayer y de hoy hace 5 min.
-- SQL_FORMAS alcanza dentro de su tope (relevo_comunidad.LIMITE_FORMAS_S: 60 s), sin el candado de la ingesta:
-- de cada red mira solo sus 8 orígenes más recientes (sin eso, esas cuatro redes lo llevaban a minutos). Todo
-- con la misma hora de referencia: un envío no queda después de los votos que trajo.
select now() as t_g \gset
insert into privado.relevo_ana_voto (fecha, estacion, rio, hora, origen, red, valor, tendencia, recibido, visto)
select prueba.hoy() - f, 'Estación grande ' || s, 'Río ' || s, lpad(h::text, 2, '0') || ':' || lpad(s::text, 2, '0'),
       k, 60000 + r, k, 'Estable', :'t_g'::timestamptz - make_interval(hours => 24 - h),
       :'t_g'::timestamptz - make_interval(hours => 24 - h)
from generate_series(0, 1) f, generate_series(0, 59) s, generate_series(0, 23) h, generate_series(1, 2) r,
     generate_series(1, 33) k;
insert into privado.relevo_ana_envio (recibido, fecha, origen, red, version, filas, votos_nuevos, descartadas)
select :'t_g'::timestamptz - make_interval(hours => 24 - h), prueba.hoy() - f, k, 60000 + r, 'grande', 60, 60, 0
from generate_series(0, 1) f, generate_series(0, 23) h, generate_series(1, 2) r, generate_series(1, 33) k;
insert into privado.relevo_ana_envio (recibido, fecha, origen, red, version, filas, votos_nuevos, descartadas)
select :'t_g'::timestamptz - interval '5 minutes', prueba.hoy() - f, k, prueba.b('red sin filas ' || r), 'grande',
       0, 0, 0
from generate_series(0, 1) f, generate_series(1, 4) r, generate_series(0, 255) k;
analyze privado.relevo_ana_voto;
analyze privado.relevo_ana_envio;
select clock_timestamp() as t_grande \gset
begin;
set local statement_timeout = '60s';
create temp table r_grande (fecha, estacion, rio, hora, valor, tendencia, redes, confirmada_en, edad, contra,
                            contra_ya, pendientes, conocida, lat, lon, umbral_alerta, umbral_emergencia,
                            departamento, provincia, unidad)
  as execute formas(prueba.hoy() - 1, prueba.hoy(), 8, prueba.hoy() - 1, prueba.hoy(), 2, 60, 60, 60, 120);
commit;
select round(extract(epoch from clock_timestamp() - :'t_grande'::timestamptz))::int as s_grande \gset
\echo 'SQL_FORMAS con el buzón grande:' :s_grande 's (tope: 60 s)'
select prueba.igual('SQL_FORMAS: con el buzón grande, todas sus formas dentro del tope (y en contra en el acto, '
                    'las cuatro redes que mandaron "[]" después)',
                    (select count(*) || ' ' || count(*) filter (where redes = 2) || ' '
                            || count(*) filter (where contra_ya = 4)
                       from r_grande where estacion like 'Estación grande %'),
                    '95040 95040 95040');
delete from privado.relevo_ana_voto where estacion like 'Estación grande %';
delete from privado.relevo_ana_envio where version = 'grande';
deallocate all;

-- ===========================================================================
-- Segunda aplicación: no cambia nada (ni las sales ni lo que el worker ya puso en ana_estacion)
-- ===========================================================================
\echo '-- segunda aplicación'
set role anon;
select prueba.igual('antes de la segunda aplicación, un teléfono vota',
                    prueba.llamar(prueba.cab('PE', '203.0.113.20'), prueba.hoy() - 1, prueba.filas('el_tigre', 'biavo')),
                    '{"ok": true, "nuevos": 2}');
reset role;
create table prueba.antes as
select (select array_agg(sal order by fecha) from privado.relevo_sal) as sales,
       (select count(*) from privado.relevo_ana_voto) as votos,
       (select count(*) from privado.relevo_ana_vista) as vistas,
       (select count(*) from privado.relevo_ana_envio) as envios,
       (select count(*) from privado.relevo_ana_rechazo) as rechazos,
       (select count(*) from privado.relevo_ana_umbral) as umbrales,
       (select array[votos, bytes, envios] from privado.relevo_ana_cuenta) as cuenta,
       (select count(*) from public.lectura_caudal where origen = 'comunidad') as comunidad;
-- lectura_caudal ganó una estación
insert into public.lectura_caudal (estacion, rio, departamento, provincia, unidad, fecha, hora, umbral_alerta,
                                   umbral_emergencia, geom)
values ('Estación nueva de prueba', 'Río de prueba', 'Junin', 'Yauli', 'm³/s', prueba.hoy(), '05:00', 1, 2,
        point(-75.0, -9.0));
begin;
\ir ../migrations/20261222220000_relevo_ana_comunidad.sql
commit;
select prueba.ok('segunda aplicación: las mismas sales',
                 (select array_agg(sal order by fecha) from privado.relevo_sal) = (select sales from prueba.antes));
select prueba.ok('segunda aplicación: los votos, lo visto, los envíos, las marcas y la cuenta intactos',
                 (select count(*) from privado.relevo_ana_voto) = (select votos from prueba.antes)
                 and (select count(*) from privado.relevo_ana_vista) = (select vistas from prueba.antes)
                 and (select count(*) from privado.relevo_ana_envio) = (select envios from prueba.antes)
                 and (select count(*) from privado.relevo_ana_rechazo) = (select rechazos from prueba.antes)
                 and (select count(*) from privado.relevo_ana_umbral) = (select umbrales from prueba.antes)
                 and (select array[votos, bytes, envios] from privado.relevo_ana_cuenta)
                     = (select cuenta from prueba.antes)
                 and (select cuenta[1] from prueba.antes) = (select votos from prueba.antes)
                 and (select cuenta[3] from prueba.antes) = (select envios from prueba.antes));
select prueba.ok('segunda aplicación: las lecturas del relevo comunitario conservan su origen',
                 (select count(*) from public.lectura_caudal where origen = 'comunidad')
                 = (select comunidad from prueba.antes)
                 and (select comunidad from prueba.antes) = 4);
select prueba.igual('segunda aplicación: no pisa lo que puso el worker',
                    (select umbral_alerta from privado.ana_estacion where estacion = 'Palmales'), 650::double precision);
select prueba.igual('segunda aplicación: agrega la estación nueva', (select count(*) from privado.ana_estacion), 11::bigint);
select prueba.igual('segunda aplicación: caudal_actual sigue con origen al final',
                    (select attname from pg_attribute where attrelid = 'public.caudal_actual'::regclass
                      order by attnum desc limit 1), 'origen');
select prueba.igual('segunda aplicación: los mismos nueve triggers, sin repetirse',
                    (select count(*) from pg_trigger
                      where tgrelid in ('privado.relevo_ana_voto'::regclass, 'privado.relevo_ana_vista'::regclass,
                                        'privado.relevo_ana_envio'::regclass)
                        and not tgisinternal), 9::bigint);
select prueba.ok('segunda aplicación: los mismos permisos',
                 has_function_privilege('anon', 'public.relevo_ana(date, jsonb, text)', 'execute')
                 and has_function_privilege('authenticated', 'public.relevo_ana(date, jsonb, text)', 'execute')
                 and not has_function_privilege('otro', 'public.relevo_ana(date, jsonb, text)', 'execute')
                 and not has_table_privilege('anon', 'privado.relevo_ana_voto', 'select, insert')
                 and (select count(*) = 1 from privado.relevo_ana_cuenta));
set role anon;
select prueba.igual('segunda aplicación: el mismo teléfono sigue siendo el mismo origen (repetido)',
                    prueba.llamar(prueba.cab('PE', '203.0.113.20'), prueba.hoy() - 1, prueba.filas('el_tigre', 'biavo')),
                    '{"ok": true, "repetido": true}');
reset role;

\o
select count(*) as comprobaciones from prueba.resultado \gset
\echo relevo_ana: :comprobaciones comprobaciones, todas bien
