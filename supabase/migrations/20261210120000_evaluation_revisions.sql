-- Keep the prior values of corrected clinical fields. The trigger writes the history
-- in the same transaction so applications cannot skip it or provide their own author.
alter table public.evaluations
  add column care_plan text not null default '' check (char_length(care_plan) <= 2000),
  add column correction_reason text check (correction_reason is null);

create table public.evaluation_revisions (
  id uuid primary key default gen_random_uuid(),
  evaluation_id uuid not null,
  patient_id uuid not null,
  user_id uuid not null references auth.users(id) on delete cascade,
  revision_no integer not null check (revision_no > 0),
  changed_at timestamptz not null default clock_timestamp(),
  changed_by uuid not null,
  reason text not null check (char_length(btrim(reason)) between 3 and 300),
  previous jsonb not null check (previous <> '{}'::jsonb),
  unique (evaluation_id, revision_no),
  foreign key (evaluation_id, patient_id, user_id)
    references public.evaluations(id, patient_id, user_id) on delete cascade
);

alter table public.evaluation_revisions enable row level security;
revoke all on public.evaluation_revisions from public, anon, authenticated;
grant select on public.evaluation_revisions to authenticated;
create policy read_own_revisions on public.evaluation_revisions for select to authenticated
  using ((select auth.uid()) = user_id and (select private.current_session_is_active()));

create function private.record_evaluation_revision()
returns trigger language plpgsql security definer set search_path = '' as $$
declare
  reason text := btrim(new.correction_reason);
  prior jsonb;
  actor uuid := (select auth.uid());
  before_values jsonb := to_jsonb(old);
  after_values jsonb := to_jsonb(new);
  next_no integer;
begin
  -- This input belongs to the current correction only. Clear it before constraints run.
  new.correction_reason := null;
  select jsonb_object_agg(field, before_values -> field) into prior
  from unnest(array[
    'date', 'wound_location', 'wound_etiology', 'pain_level', 'exudate_amount', 'exudate_type',
    'border_characteristics', 'periwound_skin', 'infection_signs', 'timers', 'comorbidities',
    'medications', 'notes', 'care_plan'
  ]) as fields(field)
  where (before_values -> field) is distinct from (after_values -> field);

  -- Retain only the fact that images/ROIs changed, without duplicating private image references.
  if new.images is distinct from old.images then
    prior := coalesce(prior, '{}'::jsonb) || '{"images":null}'::jsonb;
  end if;
  if prior is null then
    return new;
  end if;

  if actor is distinct from old.user_id or not (select private.current_session_is_active()) then
    raise exception using errcode = '42501', message = 'An active owner session is required';
  end if;
  if reason is null or char_length(reason) not between 3 and 300 then
    raise exception using errcode = '23514', message = 'A correction reason is required';
  end if;

  -- PostgreSQL serializes updates of the parent row before invoking this trigger.
  select coalesce(max(revision_no), 0) + 1 into next_no
  from public.evaluation_revisions where evaluation_id = old.id;
  insert into public.evaluation_revisions(evaluation_id, patient_id, user_id, revision_no, changed_by, reason, previous)
  values (old.id, old.patient_id, old.user_id, next_no, actor, reason, prior);
  return new;
end;
$$;
revoke all on function private.record_evaluation_revision() from public, anon, authenticated;

create trigger evaluations_record_revision
  before update on public.evaluations
  for each row execute function private.record_evaluation_revision();

-- Older analyses keep unknown review status. New clinical saves require the owner's explicit
-- confirmation and a current image on the linked assessment.
alter table public.analysis_results
  add column review_confirmed boolean not null default false,
  add column reviewed_at timestamptz,
  add column reviewed_by uuid;

create function private.record_analysis_review()
returns trigger language plpgsql security invoker set search_path = '' as $$
begin
  if not new.review_confirmed
     or new.user_id is distinct from (select auth.uid())
     or (new.result_data -> 'canAnalyze') is distinct from 'true'::jsonb
     or not exists (
       select 1 from public.evaluations as evaluation
       where evaluation.id = new.assessment_id
         and evaluation.patient_id = new.patient_id
         and evaluation.user_id = new.user_id
         and jsonb_typeof(evaluation.images) = 'array'
         and evaluation.images @> jsonb_build_array(jsonb_build_object('id', new.result_data ->> 'imageId'))
     )
  then
    raise exception using errcode = '23514', message = 'A reviewed analysis for a linked assessment image is required';
  end if;
  new.reviewed_at := clock_timestamp();
  new.reviewed_by := (select auth.uid());
  return new;
end;
$$;
revoke all on function private.record_analysis_review() from public, anon, authenticated;

create trigger analysis_results_record_review
  before insert on public.analysis_results
  for each row execute function private.record_analysis_review();

revoke update on public.analysis_results from public, anon, authenticated;
