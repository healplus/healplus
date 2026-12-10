begin;
create extension if not exists pgtap with schema extensions;
select plan(13);

insert into auth.users(id, email) values
 ('00000000-0000-0000-0000-0000000000a1', 'alice-analysis@example.test'),
 ('00000000-0000-0000-0000-0000000000b2', 'bob-analysis@example.test');
insert into auth.sessions(id, user_id, created_at, updated_at) values
 ('10000000-0000-0000-0000-0000000000a1','00000000-0000-0000-0000-0000000000a1', now(), now()),
 ('10000000-0000-0000-0000-0000000000b2','00000000-0000-0000-0000-0000000000b2', now(), now());
insert into public.patients(id, user_id, name) values
 ('20000000-0000-0000-0000-0000000000a1','00000000-0000-0000-0000-0000000000a1','Synthetic A'),
 ('20000000-0000-0000-0000-0000000000b2','00000000-0000-0000-0000-0000000000b2','Synthetic B');
insert into public.evaluations(id, user_id, patient_id, date) values
 ('30000000-0000-0000-0000-0000000000a1','00000000-0000-0000-0000-0000000000a1','20000000-0000-0000-0000-0000000000a1','2026-12-09');

select ok(not has_table_privilege('anon', 'public.wound_analysis_results', 'SELECT'), 'Guests cannot read analyses');

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000a1","role":"authenticated","session_id":"10000000-0000-0000-0000-0000000000a1"}', true);
select lives_ok($$insert into public.wound_analysis_results(id, owner_uid, patient_id, evaluation_id, request_hash, idempotency_key, payload) values ('40000000-0000-0000-0000-0000000000a1','00000000-0000-0000-0000-0000000000a1','20000000-0000-0000-0000-0000000000a1','30000000-0000-0000-0000-0000000000a1', repeat('a', 64), 'retry-key-0001', '{"synthetic":true}')$$, 'Own analysis for an own evaluation is saved');
select throws_ok($$insert into public.wound_analysis_results(id, owner_uid, patient_id, request_hash, payload) values ('40000000-0000-0000-0000-0000000000a2','00000000-0000-0000-0000-0000000000a1','20000000-0000-0000-0000-0000000000b2', repeat('a', 64), '{}')$$, '23503', null, 'Cannot attach an analysis to a foreign patient');
select throws_ok($$insert into public.wound_analysis_results(id, owner_uid, request_hash, payload) values ('40000000-0000-0000-0000-0000000000a3','00000000-0000-0000-0000-0000000000b2', repeat('a', 64), '{}')$$, '42501', null, 'Cannot create an analysis for another user');
select throws_ok($$insert into public.wound_analysis_results(id, owner_uid, request_hash, idempotency_key, payload) values ('40000000-0000-0000-0000-0000000000a4','00000000-0000-0000-0000-0000000000a1', repeat('b', 64), 'retry-key-0001', '{}')$$, '23505', null, 'The same idempotency key is refused twice for one owner');
select is((select count(*) from (select 1 from public.wound_analysis_results) rows), 1::bigint, 'Only own analysis visible');
select throws_ok($$update public.wound_analysis_results set payload = '{}' where id = '40000000-0000-0000-0000-0000000000a1'$$, '42501', null, 'Analyses are immutable');
select throws_ok($$insert into public.wound_analysis_results(id, owner_uid, request_hash, idempotency_key, payload) values ('40000000-0000-0000-0000-0000000000a5','00000000-0000-0000-0000-0000000000a1', repeat('c', 64), 'short', '{}')$$, '23514', null, 'Malformed idempotency keys are refused');

select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000b2","role":"authenticated","session_id":"10000000-0000-0000-0000-0000000000b2"}', true);
select is((select count(*) from public.wound_analysis_results where id = '40000000-0000-0000-0000-0000000000a1'), 0::bigint, 'Other user cannot read a known analysis');
select lives_ok($$insert into public.wound_analysis_results(id, owner_uid, request_hash, idempotency_key, payload) values ('40000000-0000-0000-0000-0000000000b1','00000000-0000-0000-0000-0000000000b2', repeat('d', 64), 'retry-key-0001', '{}')$$, 'The same key under another owner does not collide');
select is((with removed as (delete from public.wound_analysis_results where id = '40000000-0000-0000-0000-0000000000a1' returning 1) select count(*) from removed), 0::bigint, 'Other user cannot delete a foreign analysis');

reset role;
delete from auth.sessions where id = '10000000-0000-0000-0000-0000000000b2';
set local role authenticated;
select is((select count(*) from public.wound_analysis_results), 0::bigint, 'Revoked session cannot read analyses');
select throws_ok($$insert into public.wound_analysis_results(id, owner_uid, request_hash, payload) values ('40000000-0000-0000-0000-0000000000b3','00000000-0000-0000-0000-0000000000b2', repeat('e', 64), '{}')$$, '42501', null, 'Revoked session cannot write analyses');
select * from finish();
rollback;
