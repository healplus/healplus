begin;
create extension if not exists pgtap with schema extensions;
select plan(24);

insert into auth.users(id, email) values
 ('00000000-0000-0000-0000-0000000000c3', 'carol-revisions@example.test'),
 ('00000000-0000-0000-0000-0000000000d4', 'dave-revisions@example.test');
insert into auth.sessions(id, user_id, created_at, updated_at) values
 ('10000000-0000-0000-0000-0000000000c3','00000000-0000-0000-0000-0000000000c3', now(), now()),
 ('10000000-0000-0000-0000-0000000000d4','00000000-0000-0000-0000-0000000000d4', now(), now());
insert into public.patients(id, user_id, name) values
 ('20000000-0000-0000-0000-0000000000c3','00000000-0000-0000-0000-0000000000c3','Synthetic C');
insert into public.evaluations(id, user_id, patient_id, date, wound_location, pain_level, notes) values
 ('30000000-0000-0000-0000-0000000000c3','00000000-0000-0000-0000-0000000000c3','20000000-0000-0000-0000-0000000000c3','2026-12-09','Left heel',4,'first note');

select ok(not has_table_privilege('anon', 'public.evaluation_revisions', 'SELECT'), 'Guests cannot read revisions');
select ok(not has_table_privilege('authenticated', 'public.evaluation_revisions', 'UPDATE'), 'Revisions cannot be updated');
select ok(not has_table_privilege('authenticated', 'public.evaluation_revisions', 'DELETE'), 'Revisions cannot be deleted');

set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000c3","role":"authenticated","session_id":"10000000-0000-0000-0000-0000000000c3"}', true);

update public.evaluations set pain_level = 7, correction_reason = 'Confirmed with the patient' where id = '30000000-0000-0000-0000-0000000000c3';
select is((select count(*) from public.evaluation_revisions), 1::bigint, 'A correction creates a revision');
select is((select previous from public.evaluation_revisions where revision_no = 1), '{"pain_level":4}'::jsonb, 'Only the changed field is listed');
select is((select (previous->>'pain_level')::int from public.evaluation_revisions where revision_no = 1), 4, 'The replaced value is kept');
select is((select changed_by from public.evaluation_revisions where revision_no = 1), '00000000-0000-0000-0000-0000000000c3'::uuid, 'The author is recorded');

update public.evaluations set notes = 'second note', wound_location = 'Right heel', correction_reason = 'Transcription corrected' where id = '30000000-0000-0000-0000-0000000000c3';
select is((select previous->>'notes' from public.evaluation_revisions where revision_no = 2), 'first note', 'Each correction keeps its own previous values');

update public.evaluations set updated_at = now() where id = '30000000-0000-0000-0000-0000000000c3';
select is((select count(*) from public.evaluation_revisions), 2::bigint, 'An update that changes no clinical field adds no revision');

select throws_ok($$update public.evaluation_revisions set previous = '{}'$$, '42501', null, 'Revisions are immutable for the owner');
select throws_ok($$insert into public.evaluation_revisions default values$$, '42501', null, 'Cannot forge a revision');
select is((select reason from public.evaluation_revisions where revision_no = 2), 'Transcription corrected', 'The reason belongs to the revision');
select is((select correction_reason from public.evaluations), null::text, 'No reason remains available for reuse');
select throws_ok($$update public.evaluations set pain_level = 3$$, '23514', 'A correction reason is required', 'Clinical updates require a reason');
select is((select pain_level from public.evaluations), 7, 'Rejected corrections leave the previous value intact');

update public.evaluations set images = '[{"id":"synthetic-image"}]', correction_reason = 'Attach reviewed image';
select throws_ok($$insert into public.analysis_results(id, user_id, patient_id, assessment_id, result_data)
values ('unreviewed','00000000-0000-0000-0000-0000000000c3','20000000-0000-0000-0000-0000000000c3','30000000-0000-0000-0000-0000000000c3','{"canAnalyze":true,"imageId":"synthetic-image"}')$$,
'23514', 'A reviewed analysis for a linked assessment image is required', 'Clinical save requires review');
select throws_ok($$insert into public.analysis_results(id, user_id, patient_id, assessment_id, result_data, review_confirmed)
values ('unlinked','00000000-0000-0000-0000-0000000000c3','20000000-0000-0000-0000-0000000000c3','30000000-0000-0000-0000-0000000000c3','{"canAnalyze":true,"imageId":"different-image"}',true)$$,
'23514', 'A reviewed analysis for a linked assessment image is required', 'A different image cannot be linked');
select throws_ok($$insert into public.analysis_results(id, user_id, patient_id, assessment_id, result_data, review_confirmed)
values ('blocked','00000000-0000-0000-0000-0000000000c3','20000000-0000-0000-0000-0000000000c3','30000000-0000-0000-0000-0000000000c3','{"canAnalyze":false,"imageId":"synthetic-image"}',true)$$,
'23514', 'A reviewed analysis for a linked assessment image is required', 'Blocked inference cannot be saved as reviewed');
select lives_ok($$insert into public.analysis_results(id, user_id, patient_id, assessment_id, result_data, review_confirmed, reviewed_by)
values ('reviewed','00000000-0000-0000-0000-0000000000c3','20000000-0000-0000-0000-0000000000c3','30000000-0000-0000-0000-0000000000c3','{"canAnalyze":true,"imageId":"synthetic-image","analyzerContractVersion":"1.0.0","analyzerModelVersion":"synthetic-v1"}',true,'00000000-0000-0000-0000-0000000000d4')$$, 'Save a reviewed result for the linked image');
select is((select reviewed_by from public.analysis_results where id = 'reviewed'), '00000000-0000-0000-0000-0000000000c3'::uuid, 'The database derives the reviewer from the active session');
select ok((select reviewed_at is not null from public.analysis_results where id = 'reviewed'), 'The database timestamps the review');
select throws_ok($$update public.analysis_results set reviewed_at = null$$, '42501', null, 'The review cannot be overwritten');

select set_config('request.jwt.claims', '{"sub":"00000000-0000-0000-0000-0000000000d4","role":"authenticated","session_id":"10000000-0000-0000-0000-0000000000d4"}', true);
select is((select count(*) from public.evaluation_revisions), 0::bigint, 'Another user cannot read the history');

reset role;
delete from public.evaluations where id = '30000000-0000-0000-0000-0000000000c3';
select is((select count(*) from public.evaluation_revisions), 0::bigint, 'Deleting the evaluation erases its history');
select * from finish();
rollback;
