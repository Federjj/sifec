-- Verdad de las alertas (auditoría del 18-12-2026): que el semáforo no se quede pegado ni mienta
-- calma cuando una fuente se cae, que un aviso provincial no vuelva EMERGENCIA todo el
-- departamento, y que los avisos hidrológicos de "SITUACIÓN ACTUAL DEL CAUDAL" cuenten.
--
-- 1. alerta.hasta: hasta cuándo vale la fila. Los avisos de SENAMHI (tipo 'aviso') y los avisos
--    hidrológicos (tipo 'aviso_hidro') la llevan con el fin oficial del aviso: la alerta vive lo
--    mismo que su polígono (aviso_vigente) aunque la tarea falle, y se va sola cuando termina.
--    Las demás (caudal y nivel_bajo de ANA) no la llevan y caducan 7 h después de escritas: la
--    ingesta las reescribe cada hora, así que una alerta de más de 7 h es de una fuente que dejó
--    de responder, y alerta_actual deja de mostrarla en vez de dejarla vigente para siempre.
-- 2. alerta.cobertura y alerta.en_capital (avisos): qué parte del departamento cubre el área del
--    aviso (estaciones dentro / estaciones del departamento) y si cubre la ciudad de referencia
--    del departamento (backend/ingesta/departamentos.py CIUDAD_REFERENCIA, la del selector). El
--    titular y el push solo toman el nivel completo de un aviso que cubre la ciudad o al menos un
--    cuarto del departamento; uno que toca solo una parte cuenta como 'aviso' ("en parte de ...").
--    null = no se sabe (filas de un worker viejo): se trata como cobertura completa, como antes.
-- 3. alerta_actual: suma esas tres columnas al final (create or replace solo deja agregar al final)
--    y aplica la caducidad por tipo.
-- 4. Sentido de los avisos hidrológicos: "SITUACIÓN ACTUAL DEL CAUDAL ..." sin un detalle que diga
--    otra cosa es 'crecida' (70 de 70 con detalle lo fueron al 18-12-2026; 407 quedaban como
--    'indeterminado' y no encendían nada). Los "... DEL NIVEL ..." de la selva siguen igual: ahí
--    hay crecidas (29) y vaciantes (22). Misma regla que senamhi_avisos_hidro.sentido_del_titulo.
--
-- Idempotente: se puede volver a correr.

alter table public.alerta add column if not exists hasta timestamptz;
alter table public.alerta add column if not exists cobertura real;
alter table public.alerta add column if not exists en_capital boolean;

alter table public.alerta drop constraint if exists alerta_cobertura_check;
alter table public.alerta add constraint alerta_cobertura_check
  check (cobertura is null or (cobertura >= 0 and cobertura <= 1));

comment on column public.alerta.hasta is
  'Hasta cuándo vale la fila. aviso y aviso_hidro: el fin oficial del aviso. null: caduca 7 h después de ts (caudal y nivel_bajo, que la ingesta reescribe cada hora); lluvia: 3 h después de su medición';
comment on column public.alerta.cobertura is
  'Avisos: fracción del departamento que cubre el área (estaciones dentro / estaciones del departamento), de 0 a 1. null = no se sabe (se trata como completa)';
comment on column public.alerta.en_capital is
  'Avisos y alertas con punto: el área o la alerta llega a la ciudad de referencia del departamento (backend/ingesta/departamentos.py CIUDAD_REFERENCIA). null = no se sabe';
comment on column public.alerta.tipo is
  'caudal | nivel_bajo (niveles de ANA) | aviso (aviso oficial de SENAMHI) | aviso_hidro (aviso hidrológico oficial de SENAMHI, crecida de un río) | lluvia (una estación midió más que la referencia de SENAMHI; no es aviso oficial)';

create or replace view public.alerta_actual with (security_invoker = true) as
select tipo, referencia, zona, nivel, detalle, valor, umbral, ventana_h, ts, lat, lon,
       hasta, cobertura, en_capital
from public.alerta
where vigente
  and case
        when tipo = 'lluvia' then ventana_h is not null and ts >= now() - interval '3 hours'
        when hasta is not null then hasta > now()
        else ts >= now() - interval '7 hours'
      end;
comment on view public.alerta_actual is
  'Alertas que se muestran: vigentes y no caducadas (lluvia: 3 h desde su medición; avisos: hasta su fin oficial; caudal y nivel_bajo: 7 h desde que se escribieron)';
grant select on public.alerta_actual to anon, authenticated;

create or replace function public.aviso_hidrologico_sentido(titulo text, significado_rojo text)
returns text language sql immutable set search_path = '' as $$
  select case
    when upper(coalesce(titulo, '')) like '%DESCENSO%' then 'descenso'
    when upper(coalesce(titulo, '')) like '%INCREMENTO%' or upper(coalesce(titulo, '')) like '%CRECIDA%' then 'crecida'
    when coalesce(significado_rojo, '') ~* '(descenso|encallamiento|estiaje|vaciante)'
     and coalesce(significado_rojo, '') !~* '(desbord|inundaci)' then 'descenso'
    when coalesce(significado_rojo, '') ~* '(desbord|inundaci)'
     and coalesce(significado_rojo, '') !~* '(descenso|encallamiento|estiaje|vaciante)' then 'crecida'
    when upper(coalesce(titulo, '')) like '%ACTUAL DEL CAUDAL%' then 'crecida'
    else 'indeterminado'
  end
$$;
comment on function public.aviso_hidrologico_sentido(text, text) is
  'Sentido de un aviso hidrológico de SENAMHI por su título y, si este no lo dice, por la leyenda del nivel rojo de su detalle; "SITUACIÓN ACTUAL DEL CAUDAL" sin detalle que lo contradiga es crecida.';

-- Los guardados se recalculan ya (el trigger vuelve a fijar el sentido en cada update).
update public.aviso_hidrologico
   set sentido = public.aviso_hidrologico_sentido(titulo, significado_rojo)
 where sentido is distinct from public.aviso_hidrologico_sentido(titulo, significado_rojo);
