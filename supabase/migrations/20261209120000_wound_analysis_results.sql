-- Canonical wound analysis resources served by POST/GET /api/v1/wound-analyses. The clinical API
-- reads and writes them with the caller's own token, so row level security is the authorisation:
-- a result is visible only to the professional who owns the patient and the evaluation it belongs to.
-- Results are immutable (no update grant); deleting one is allowed so a record can be erased.
create table if not exists public.wound_analysis_results (
  id uuid primary key,
  owner_uid uuid not null references auth.users(id) on delete cascade,
  patient_id uuid,
  evaluation_id uuid,
  request_hash text not null check (length(request_hash) = 64),
  idempotency_key text check (idempotency_key is null or idempotency_key ~ '^[A-Za-z0-9._:-]{8,128}$'),
  status text not null default 'completed' check (status = 'completed'),
  payload jsonb not null,
  created_at timestamptz not null default now(),
  -- A retry with the same key must find the first result; keys of different owners never collide.
  unique (owner_uid, idempotency_key),
  foreign key (patient_id, owner_uid) references public.patients(id, user_id) on delete cascade,
  foreign key (evaluation_id, patient_id, owner_uid) references public.evaluations(id, patient_id, user_id) on delete cascade,
  check (evaluation_id is null or patient_id is not null)
);

create index if not exists wound_analysis_results_owner_created on public.wound_analysis_results(owner_uid, created_at desc);
create index if not exists wound_analysis_results_patient_owner on public.wound_analysis_results(patient_id, owner_uid);

alter table public.wound_analysis_results enable row level security;
-- Supabase default privileges grant everything to these roles, so remove it before granting back.
revoke all on public.wound_analysis_results from anon, authenticated;
grant select, insert, delete on public.wound_analysis_results to authenticated;
create policy own_records on public.wound_analysis_results for all to authenticated
  using ((select auth.uid()) = owner_uid) with check ((select auth.uid()) = owner_uid);
-- Restrictive, so a revoked session loses access even though the token is still unexpired.
create policy session_owner_boundary on public.wound_analysis_results as restrictive for all to authenticated
  using ((select auth.uid()) = owner_uid and (select private.current_session_is_active()))
  with check ((select auth.uid()) = owner_uid and (select private.current_session_is_active()));
