// The normative access control contract (docs/security/access-control-contract.v1.json).
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { test } from 'node:test';

import { PROJECT_ROOT } from './validate-pilot-gate.mjs';

const contract = JSON.parse(readFileSync(resolve(PROJECT_ROOT, 'docs/security/access-control-contract.v1.json'), 'utf-8'));
const actions = Object.fromEntries(contract.critical_actions.map(action => [action.id, action]));
const includesAll = (list, expected) => expected.every(item => list.includes(item));

test('provisional, deny by default and with unique entries', () => {
  assert.equal(contract.status, 'provisional');
  assert.equal(contract.deny_by_default, true);
  const ids = contract.critical_actions.map(action => action.id);
  assert.equal(new Set(ids).size, ids.length);
  assert.equal(new Set(contract.test_scenarios).size, contract.test_scenarios.length);
});

test('every critical action has an explicit role decision', () => {
  const roles = new Set(Array.isArray(contract.roles) ? contract.roles : Object.keys(contract.roles));
  const availability = new Set(['enabled', 'denied', 'disabled_pending_governance', 'out_of_scope']);
  for (const action of contract.critical_actions) {
    assert.ok(action.authorized_roles.every(role => roles.has(role)), action.id);
    assert.ok(availability.has(action.availability), action.id);
    assert.ok(action.requirements.length > 0, action.id);
    if (action.availability === 'enabled') {
      assert.ok(action.authorized_roles.length > 0, action.id);
      assert.ok(['any', 'all'].includes(action.authorization_mode), action.id);
    } else if (action.authorized_roles.length === 0) {
      assert.equal(action.authorization_mode, 'none', action.id);
    }
  }
});

test('administration never implies clinical access', () => {
  for (const id of [
    'institution_clinical_resource.create', 'institution_clinical_resource.read', 'institution_clinical_resource.update',
    'institution_clinical_media.upload', 'institution_clinical_resource.export', 'institution_clinical_ai.request',
  ]) {
    assert.deepEqual(actions[id].authorized_roles, ['institution_member'], id);
    assert.ok(includesAll(actions[id].requirements, ['active_membership', 'explicit_resource_assignment']), id);
  }
  assert.ok(contract.invariants.includes('administration_does_not_imply_clinical_access'));
});

test('invitation and revocation are fail closed', () => {
  const acceptance = actions['membership.accept_invitation'];
  assert.deepEqual(acceptance.authorized_roles, ['invited_account']);
  assert.ok(includesAll(acceptance.requirements, ['authenticated_identity_matches_invitee', 'valid_unexpired_invitation', 'explicit_acceptance']));
  assert.ok(includesAll(actions['membership.remove_member'].requirements, ['revoke_membership_before_reassigning_work', 'invalidate_or_revalidate_session', 'audited_operation']));
  assert.ok(actions['membership.revoke_invitation'].requirements.includes('target_invitation_within_grant_scope'));
  assert.ok(includesAll(actions['membership.invite_member'].requirements, ['target_role_is_institution_member', 'cannot_invite_admin_or_owner']));
  const inviteAdmin = actions['membership.invite_admin'];
  assert.deepEqual(inviteAdmin.authorized_roles, ['institution_owner']);
  assert.ok(includesAll(inviteAdmin.requirements, ['target_role_is_institution_access_admin', 'cannot_invite_owner']));
  const leave = actions['membership.leave'];
  assert.ok(!leave.authorized_roles.includes('institution_owner'));
  assert.ok(leave.requirements.includes('target_is_self'));
  assert.ok(includesAll(contract.invariants, ['invitation_does_not_grant_data_access', 'revocation_is_checked_server_side_on_every_request']));
});

test('ownership cannot change silently', () => {
  const regular = actions['technical_ownership.update_as_regular_field'];
  assert.deepEqual(regular.authorized_roles, []);
  assert.equal(regular.availability, 'denied');
  const transfer = actions['technical_ownership.transfer_personal_to_institution'];
  assert.equal(transfer.authorization_mode, 'all');
  assert.equal(transfer.availability, 'disabled_pending_governance');
  assert.deepEqual([...transfer.authorized_roles].sort(), ['institution_owner', 'personal_owner']);
  assert.ok(includesAll(transfer.requirements, ['explicit_two_party_confirmation', 'enumerated_resource_set', 'audited_operation']));
  assert.ok(includesAll(contract.invariants, ['ownership_is_immutable_in_ordinary_updates', 'ownership_transfer_requires_explicit_flow']));
});

test('institution owner transfer requires two distinct typed actors', () => {
  const transfer = actions['institution_owner.transfer'];
  assert.equal(transfer.authorization_mode, 'all');
  assert.deepEqual(transfer.required_actors, [
    { actor: 'current_owner', role: 'institution_owner' },
    { actor: 'incoming_owner', role: 'institution_access_admin' },
  ]);
  assert.ok(includesAll(transfer.requirements, [
    'authenticated_current_owner', 'authenticated_incoming_owner', 'distinct_identities',
    'incoming_owner_has_active_membership', 'explicit_two_party_confirmation',
  ]));
});

test('clinical media upload is scoped and validated', () => {
  const upload = actions['institution_clinical_media.upload'];
  assert.deepEqual(upload.authorized_roles, ['institution_member']);
  assert.ok(includesAll(upload.requirements, [
    'active_membership', 'explicit_resource_assignment', 'parent_resource_owner_match', 'server_generated_storage_path',
    'validated_declared_content_type', 'validated_actual_content_and_format', 'validated_size',
  ]));
});

test('out of scope and pending sensitive operations are not enabled', () => {
  assert.equal(actions['technical_ownership.transfer_between_institutions'].availability, 'out_of_scope');
  assert.equal(actions['technical_ownership.transfer_institution_to_personal'].availability, 'disabled_pending_governance');
  assert.equal(actions['clinical_resource.hard_delete'].availability, 'disabled_pending_governance');
  assert.equal(actions['institution.audit_metadata.read'].availability, 'disabled_pending_governance');
  assert.deepEqual(actions['institution.audit_metadata.read'].authorized_roles, []);
  assert.ok(includesAll(contract.scope.excluded, ['scim', 'definitive_regulatory_rbac', 'cross_institution_sharing']));
});

test('expected security scenarios are normative', () => {
  assert.deepEqual([...contract.test_scenarios].sort(), [
    'access_admin_cannot_invite_admin_or_owner', 'accepted_member_has_no_clinical_access_without_assignment',
    'account_switch_clears_sensitive_client_state', 'admin_without_clinical_assignment_cannot_read_clinical_data',
    'cross_institution_access_is_denied', 'expired_replayed_or_wrong_identity_invite_is_denied',
    'invite_grants_no_access_before_acceptance', 'known_resource_id_does_not_bypass_scope',
    'last_owner_cannot_leave_without_explicit_transfer', 'ordinary_update_cannot_change_owner',
    'personal_to_institution_transfer_stays_disabled', 'revocation_does_not_change_resource_owner_or_history',
    'revoked_member_is_denied_on_next_request', 'revoked_or_cross_scope_clinical_media_upload_is_denied',
    'work_reassignment_does_not_change_owner',
  ].sort());
});
