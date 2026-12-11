// SPEC §8. Hand-written, zero dependencies. Feature stories add the rest.

/** `GET /health` (public). */
export type HealthResponse = { ok: true };

// ---------- primitives (SPEC §8) ----------
export type UUID = string; // RFC 4122 v4
export type ISODateTime = string; // "2026-11-08T10:12:00.000Z"
export type ISODate = string; // "2026-11-08"

export type Role = 'owner' | 'member';
export type Module = 'shopping' | 'pantry' | 'maintenance';

/** Columns present on every household-scoped row. Server-owned fields are readonly. */
export interface Synced {
  id: UUID;
  household_id: UUID;
  readonly created_at: ISODateTime;
  readonly updated_at: ISODateTime;
  deleted_at: ISODateTime | null;
  readonly sync_seq: number;
}

// ---------- shopping (SPEC §8) ----------
export type ListItemSource = 'manual' | 'pantry' | 'maintenance' | 'template' | 'recipe';

// ---------- maintenance (SPEC §8) ----------
export interface House extends Synced {
  name: string;
  address: string | null;
  build_year: number | null;
  notes: string | null;
}

export type Season = 'spring' | 'summer' | 'autumn' | 'winter';

export interface MaintTask extends Synced {
  house_id: UUID | null;
  asset_id: UUID | null;
  title: string;
  description: string | null;
  rrule: string | null; // RFC 5545 RRULE value, e.g. "FREQ=MONTHLY;INTERVAL=3"; null = one-off
  next_due: ISODate | null;
  assigned_to: UUID | null;
  season: Season | null;
}

export interface MaintLog extends Synced {
  task_id: UUID | null;
  asset_id: UUID | null;
  done_at: ISODate;
  done_by: UUID | null;
  contractor_id: UUID | null;
  cost: number | null;
  notes: string | null;
}

/**
 * `POST /tasks/{id}/done` body (MAINT-05). `done_by` defaults to the caller when absent (null records nobody).
 * `done_at` must be a real calendar date.
 */
export interface MaintLogInput {
  done_at: ISODate;
  done_by?: UUID | null;
  contractor_id?: UUID | null;
  cost?: number | null;
  notes?: string | null;
}

/** `POST /tasks/{id}/done` response: the log row and the task with `next_due` rolled (unchanged for a one-off). */
export type DoneTaskResponse = { log: MaintLog; task: MaintTask };

export interface Store extends Synced {
  name: string;
}

export interface ShoppingList extends Synced {
  name: string;
  store_id: UUID | null;
  is_template: boolean;
  readonly share_token: string | null; // server-owned: written only by POST/DELETE /lists/{id}/share, never by a sync upsert
  archived_at: ISODateTime | null;
}

export interface ListItem extends Synced {
  list_id: UUID;
  name: string;
  readonly name_key: string;
  quantity: number | null;
  unit: string | null;
  note: string | null;
  barcode: string | null;
  checked: boolean;
  checked_at: ISODateTime | null;
  checked_by: UUID | null;
  manual_position: number | null;
  source: ListItemSource;
  pantry_item_id: UUID | null;
  maint_task_id: UUID | null;
  created_by: UUID | null;
}

/** Learned aisle position of one item name at one store (SPEC §8, SHOP-06). No `id`, so /sync cannot carry it. */
export interface StoreItemOrder {
  household_id: UUID;
  store_id: UUID;
  name_key: string;
  mean_position: number;
  samples: number;
  readonly sync_seq: number;
}

export interface ItemPrice extends Synced {
  store_id: UUID;
  name_key: string; // client-written, normalised by the database to match ListItem.name_key
  price: number;
  seen_at: ISODateTime;
}

// ---------- core ----------
export interface Profile {
  id: UUID;
  display_name: string;
  avatar_path: string | null;
  readonly created_at: ISODateTime;
  readonly updated_at: ISODateTime;
}

export interface Household extends Omit<Synced, 'household_id'> {
  name: string;
  created_by: UUID;
  module_shopping: boolean;
  module_pantry: boolean;
  module_maintenance: boolean;
  currency: string; // ISO 4217
}

/** `POST /households` body. Trimmed-non-empty is checked by the API (`validation`). */
export type CreateHouseholdRequest = { name: string };

/** Error body for every non-2xx response (SPEC §7, §8). */
export interface ApiError {
  error: { code: string; message: string };
}

export interface Member {
  household_id: UUID;
  user_id: UUID;
  role: Role;
  joined_at: ISODateTime;
  left_at: ISODateTime | null;
  readonly updated_at: ISODateTime;
  readonly sync_seq: number;
}

export interface Invite extends Synced {
  code: string;
  role: Role;
  created_by: UUID;
  expires_at: ISODateTime;
  max_uses: number;
  uses: number;
}

/** `POST /households/{id}/invites` body. Ranges are checked by the API (`validation`). */
export type CreateInviteRequest = { role?: Role; expires_in_days?: number; max_uses?: number };

/** `POST /tasks/{id}/consumables-to-list` body (X3): the list the task's consumables are put on. */
export type ConsumablesToListRequest = { list_id: UUID };

/** `PATCH /households/{id}/modules` body. Partial; the API requires at least one flag (`validation`). */
export type UpdateModulesRequest = { shopping?: boolean; pantry?: boolean; maintenance?: boolean };

/**
 * A sentence a member sees on Home (SPEC §8, CORE-08). Written server-side (X6); clients only read it,
 * so there is no request type. `module` is `core` for household-level events.
 */
export interface Activity extends Synced {
  actor_id: UUID | null;
  module: Module | 'core';
  entity: string;
  entity_id: UUID;
  action: string;
  summary: string;
}

/** `POST /invites/{code}/accept` response. */
export type AcceptInviteResponse = { household_id: UUID };

// ---------- attachments (CORE-11) ----------
/** Entities that can carry an attachment (SPEC §4.1 CORE-11). Maps to a table in the API, never from input. */
export type AttachmentEntity = 'pantry_item' | 'asset' | 'maint_log';

export interface Attachment extends Synced {
  entity: string;
  entity_id: UUID;
  storage_path: string;
  mime: string;
  size_bytes: number;
  created_by: UUID | null;
}

/** `POST /attachments/sign` body. Mime and size limits are checked by the API (`validation`). */
export type SignAttachmentRequest = {
  household_id: UUID;
  entity: AttachmentEntity;
  entity_id: UUID;
  filename: string;
  mime: string;
  size: number;
};

/** `POST /attachments/sign` response: the row exists; the client PUTs the bytes to `upload_url`. */
export type SignAttachmentResponse = {
  attachment_id: UUID;
  upload_url: string;
  storage_path: string;
};

// ---------- recipes (PANT-12) ----------
export interface Recipe extends Synced {
  name: string;
  instructions: string | null;
}

export interface RecipeIngredient extends Synced {
  recipe_id: UUID;
  name: string;
  readonly name_key: string;
  quantity: number | null;
  unit: string | null;
}

// ---------- pantry usage (PANT-11) ----------
/** `GET /pantry/usage` row (SPEC §8): average weekly use of one item name, from `used` movements. */
export interface UsageStat {
  name_key: string;
  name: string;
  unit: string | null;
  per_week: number;
  last_restocked: ISODate | null;
}

// ---------- products (SHOP-10) ----------
/** `GET /products/{barcode}` response (SPEC §8). `source` and `fetched_at` stay server-side. */
export interface Product {
  barcode: string;
  name: string;
  brand: string | null;
  category: string | null;
  image_url: string | null;
  default_unit: string | null;
}

// ---------- share links (SHOP-13) ----------
/** `POST /lists/{id}/share` response: the public URL of the read-only view. */
export type ShareLinkResponse = { url: string };

/** `GET /shared/{token}` response (SPEC §11): the list name and unchecked items only, no ids. */
export type SharedListResponse = {
  list: { name: string };
  items: Array<{ name: string; quantity: number | null }>;
};

// ---------- notification preferences (CORE-12) ----------
export type NotificationType = 'eat_soon' | 'low_stock' | 'task_due' | 'warranty' | 'activity';

/** One switch per (user, household, type). A missing row means enabled. */
export interface NotificationPref {
  user_id: UUID;
  household_id: UUID;
  type: NotificationType;
  enabled: boolean;
}

// ---------- pantry (SPEC §8) ----------
export type LocationKind = 'fridge' | 'freezer' | 'pantry' | 'other';

export interface Location extends Synced {
  name: string;
  kind: LocationKind;
}

export interface Category extends Synced {
  name: string;
  /** Usual shelf life in days (1..3650); null when it has none. */
  default_shelf_days: number | null;
}

/** PANT-13: 1 `from_unit` = `factor` `to_unit`. Keyed by (household_id, from_unit, to_unit); no id, no soft delete. */
export interface UnitConversion {
  household_id: UUID;
  from_unit: string;
  to_unit: string;
  factor: number;
}

export interface PantryItem extends Synced {
  location_id: UUID | null;
  category_id: UUID | null;
  name: string;
  readonly name_key: string;
  readonly quantity: number;        // changed only via PantryMovement
  unit: string | null;
  low_threshold: number | null;
  auto_add: boolean;
  barcode: string | null;
  added_at: ISODate;
  expires_at: ISODate | null;
  note: string | null;
}

export interface PantryMovement extends Synced {
  pantry_item_id: UUID;
  delta: number;
  reason: MovementReason;
  actor_id: UUID | null;
}

// ---------- sync (SPEC §6.2, §6.3) ----------
export type MovementReason = 'added' | 'used' | 'restocked' | 'discarded' | 'adjusted';

export type SyncTable =
  | 'household' | 'member' | 'invite' | 'activity' | 'attachment'
  | 'store' | 'shopping_list' | 'list_item' | 'store_item_order' | 'item_price'
  | 'location' | 'category' | 'pantry_item' | 'pantry_movement' | 'notification'
  | 'unit_conversion' | 'recipe' | 'recipe_ingredient'
  | 'house' | 'contractor' | 'asset' | 'maint_task' | 'task_consumable' | 'maint_log';

export interface MutationUpsert {
  id: UUID;
  table: SyncTable;
  op: 'upsert';
  row_id: UUID;
  data: Record<string, unknown>; // row fields minus server-owned columns
  client_ts: ISODateTime;
}
export interface MutationDelete {
  id: UUID;
  table: SyncTable;
  op: 'delete';
  row_id: UUID;
  client_ts: ISODateTime;
}
export interface MutationDelta {
  id: UUID;
  table: 'pantry_item';
  op: 'delta';
  row_id: UUID;
  data: { field: 'quantity'; delta: number; reason: MovementReason };
  client_ts: ISODateTime;
}
export type Mutation = MutationUpsert | MutationDelete | MutationDelta;

export interface SyncPushRequest {
  household_id: UUID;
  mutations: Mutation[];
}
export interface SyncRejection {
  id: UUID;
  reason: 'rls_denied' | 'validation' | 'unknown_table' | 'module_disabled';
  detail: string;
}
export interface SyncPushResponse {
  applied: UUID[];
  rejected: SyncRejection[];
}
export interface SyncPullResponse {
  cursor: number;
  has_more: boolean;
  changes: Partial<Record<SyncTable, unknown[]>>;
}

// ---------- push (PANT-16) ----------
/** A row of the in-app inbox (DESIGN B10). Written by the cron and triggers; a client only sets `read_at`. */
export interface Notification {
  id: UUID;
  household_id: UUID;
  user_id: UUID;
  type: string;
  title: string;
  body: string;
  data: Record<string, unknown>;
  readonly created_at: ISODateTime;
  sent_at: ISODateTime | null;
  read_at: ISODateTime | null;
  readonly updated_at: ISODateTime;
  readonly sync_seq: number;
}

export type DevicePlatform = 'ios' | 'android' | 'web';

/** `POST /devices` body: the push token of this install. Web tokens are the JSON of a PushSubscription. */
export type RegisterDeviceRequest = { platform: DevicePlatform; token: string };

/** `POST /internal/cron/deliver-notifications` response: notifications marked sent by this run. */
export type DeliverNotificationsResponse = { sent: number };
