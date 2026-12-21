-- El semáforo dice el nivel de AHORA, no el de un día futuro del aviso (18-12-2026).
--
-- El aviso 522 de SENAMHI (lluvias del 18 al 20 dic) traía su mapa rojo solo para el 20. La alerta
-- tomaba el nivel más alto de todos los días del aviso, así que el 18 en la noche Cajamarca ya
-- marcaba EMERGENCIA en "Tu zona ahora" y el push lo anunció como si fuera en ese momento.
--
-- 1. alerta.desde: desde cuándo vale la fila. Los avisos de SENAMHI guardan una fila por día (mapa),
--    departamento y nivel, con el desde y el hasta de ese día; alerta_actual no muestra una fila
--    antes de su desde, así el semáforo cambia solo a medianoche aunque el worker esté detenido.
--    Los días que vienen se siguen viendo en los avisos (aviso_vigente), en el titular ("SENAMHI
--    prevé lluvias de nivel rojo el domingo 20") y en un push de previsión que sale una sola vez.
-- 2. push_estado.prevision / prevision_en: la última previsión enviada a la zona (clave del aviso,
--    día y nivel), para no repetirla. push_estado.pendiente / pendiente_desde: un nivel visto que
--    aún no se confirmó (la calma se envía solo cuando se confirma con datos frescos).
--
-- Idempotente: se puede volver a correr.

alter table public.alerta add column if not exists desde timestamptz;
comment on column public.alerta.desde is
  'Desde cuándo vale la fila (avisos de SENAMHI: el inicio de su mapa del día). null = ya vale. alerta_actual no la muestra antes: el semáforo dice el nivel de ahora y no el de un día futuro del aviso';

create or replace view public.alerta_actual with (security_invoker = true) as
select tipo, referencia, zona, nivel, detalle, valor, umbral, ventana_h, ts, lat, lon,
       hasta, cobertura, en_capital, desde
from public.alerta
where vigente
  and (desde is null or desde <= now())
  and case
        when tipo = 'lluvia' then ventana_h is not null and ts >= now() - interval '3 hours'
        when hasta is not null then hasta > now()
        else ts >= now() - interval '7 hours'
      end;
comment on view public.alerta_actual is
  'Alertas que se muestran: vigentes, ya empezadas (desde) y no caducadas (lluvia: 3 h desde su medición; avisos: hasta su fin oficial; caudal y nivel_bajo: 7 h desde que se escribieron)';
grant select on public.alerta_actual to anon, authenticated;

alter table public.push_estado add column if not exists prevision text;
alter table public.push_estado add column if not exists prevision_en timestamptz;
alter table public.push_estado add column if not exists pendiente text;
alter table public.push_estado add column if not exists pendiente_desde timestamptz;
alter table public.push_estado drop constraint if exists push_estado_pendiente_check;
alter table public.push_estado add constraint push_estado_pendiente_check
  check (pendiente is null or pendiente in ('normal', 'aviso', 'alerta', 'emergencia', 'sin_dato'));
comment on column public.push_estado.prevision is
  'Última previsión enviada a la zona (un día futuro de un aviso que sube el nivel a alerta o emergencia): clave del aviso, día y nivel. Evita repetirla';
comment on column public.push_estado.prevision_en is 'Cuándo se envió esa previsión';
comment on column public.push_estado.pendiente is
  'Nivel visto en una corrida y todavía no confirmado (por ejemplo la calma, que se envía solo cuando datos frescos la confirman)';
comment on column public.push_estado.pendiente_desde is 'Desde cuándo se ve ese nivel pendiente';
