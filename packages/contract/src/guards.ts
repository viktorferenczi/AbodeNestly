// Hand-written type guards for request bodies (SPEC §8).
import type {
  CreateHouseholdRequest,
  Mutation,
  SyncPushRequest,
  CreateInviteRequest,
  SignAttachmentRequest,
  ConsumablesToListRequest,
  MaintLogInput,
  ApplyTemplateRequest,
  UpdateModulesRequest,
  RegisterDeviceRequest,
} from './types.ts';

function isRecord(v: unknown): v is Record<string, unknown> {
  return typeof v === 'object' && v !== null && !Array.isArray(v);
}

export function isCreateHouseholdRequest(v: unknown): v is CreateHouseholdRequest {
  return isRecord(v) && typeof v.name === 'string';
}

const absentOrInteger = (v: unknown): boolean => v === undefined || Number.isInteger(v);

export function isCreateInviteRequest(v: unknown): v is CreateInviteRequest {
  return (
    isRecord(v) &&
    (v.role === undefined || v.role === 'owner' || v.role === 'member') &&
    absentOrInteger(v.expires_in_days) &&
    absentOrInteger(v.max_uses)
  );
}

const absentOrBoolean = (v: unknown): boolean => v === undefined || typeof v === 'boolean';

export function isConsumablesToListRequest(v: unknown): v is ConsumablesToListRequest {
  return isRecord(v) && isUuidString(v.list_id);
}

/** A real calendar date as `YYYY-MM-DD` (rejects `2026-02-30` and anything with a time part). */
export function isIsoDate(v: unknown): v is string {
  if (typeof v !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(v)) return false;
  const d = new Date(`${v}T00:00:00Z`);
  return !Number.isNaN(d.getTime()) && d.toISOString().slice(0, 10) === v;
}

const absentOrNull = (v: unknown, ok: (x: unknown) => boolean): boolean => v === undefined || v === null || ok(v);

export function isMaintLogInput(v: unknown): v is MaintLogInput {
  return (
    isRecord(v) &&
    isIsoDate(v.done_at) &&
    absentOrNull(v.done_by, isUuidString) &&
    absentOrNull(v.contractor_id, isUuidString) &&
    absentOrNull(v.cost, (x) => typeof x === 'number' && Number.isFinite(x) && x >= 0) &&
    absentOrNull(v.notes, (x) => typeof x === 'string')
  );
}

export function isApplyTemplateRequest(v: unknown): v is ApplyTemplateRequest {
  return (
    isRecord(v) &&
    (v.house_id === undefined || isUuidString(v.house_id)) &&
    (v.household_id === undefined || isUuidString(v.household_id))
  );
}

export function isUpdateModulesRequest(v: unknown): v is UpdateModulesRequest {
  return (
    isRecord(v) &&
    absentOrBoolean(v.shopping) &&
    absentOrBoolean(v.pantry) &&
    absentOrBoolean(v.maintenance)
  );
}

const ATTACHMENT_ENTITIES: readonly unknown[] = ['pantry_item', 'asset', 'maint_log'];

// Shape only; mime/size/UUID rules are the API's `validation` errors.
export function isSignAttachmentRequest(v: unknown): v is SignAttachmentRequest {
  return (
    isRecord(v) &&
    typeof v.household_id === 'string' &&
    ATTACHMENT_ENTITIES.includes(v.entity) &&
    typeof v.entity_id === 'string' &&
    typeof v.filename === 'string' &&
    typeof v.mime === 'string' &&
    Number.isInteger(v.size)
  );
}

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const isUuidString = (v: unknown): v is string => typeof v === 'string' && UUID_RE.test(v);

const MOVEMENT_REASONS: readonly unknown[] = ['added', 'used', 'restocked', 'discarded', 'adjusted'];

// Envelope shape only (SPEC §6.2). Whether the table exists or the columns are allowed is the
// API's per-mutation `unknown_table` / `validation` rejection, so one bad mutation never fails the push.
// That includes a delta on any table other than pantry_item (checked in pushMutations).
export function isMutation(v: unknown): v is Mutation {
  if (!isRecord(v)) return false;
  if (!isUuidString(v.id) || !isUuidString(v.row_id) || typeof v.table !== 'string') return false;
  if (typeof v.client_ts !== 'string') return false;
  if (v.op === 'delete') return true;
  if (v.op === 'upsert') return isRecord(v.data);
  if (v.op === 'delta') {
    const d = v.data;
    return (
      isRecord(d) &&
      d.field === 'quantity' &&
      typeof d.delta === 'number' &&
      Number.isFinite(d.delta) &&
      MOVEMENT_REASONS.includes(d.reason)
    );
  }
  return false;
}

export const MAX_PUSH_MUTATIONS = 500;

export function isSyncPushRequest(v: unknown): v is SyncPushRequest {
  return (
    isRecord(v) &&
    isUuidString(v.household_id) &&
    Array.isArray(v.mutations) &&
    v.mutations.length <= MAX_PUSH_MUTATIONS &&
    v.mutations.every(isMutation)
  );
}

export const MAX_DEVICE_TOKEN_LENGTH = 4096;

const DEVICE_PLATFORMS: readonly unknown[] = ['ios', 'android', 'web'];

// Shape only; an empty or oversized token is the API's `validation` error.
export function isRegisterDeviceRequest(v: unknown): v is RegisterDeviceRequest {
  return isRecord(v) && DEVICE_PLATFORMS.includes(v.platform) && typeof v.token === 'string';
}
