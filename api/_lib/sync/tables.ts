// Allow-list for GET/POST /sync (SPEC §6, node-backend skill). Table and column names reach SQL only
// from here, never from request input. Each later `-db` story registers its own table in this file.

type PullOnly = { scope: 'id' | 'household_id'; push: false };
// `deletable: false`: the table has no `deleted_at`, so a `delete` mutation is a validation rejection, not a SQL error.
type Pushable = { scope: 'household_id'; push: true; columns: readonly string[]; deletable?: false };
export type SyncTableDef = PullOnly | Pushable;

// Dropped silently from an upsert unless the table's `columns` names the key: the server owns them (SPEC §6.2). `id` comes from `row_id` and
// `household_id` is forced to the request's; the rest are written by defaults, triggers or the share endpoints.
export const SERVER_OWNED: ReadonlySet<string> = new Set([
  'id',
  'household_id',
  'created_at',
  'updated_at',
  'sync_seq',
  'name_key',
  'share_token',
]);

// Pull-only tables are written by API endpoints, triggers or other stories (household, member, invite,
// activity, attachment) or have no `id` to key a mutation on (member, store_item_order, unit_conversion).
export const SYNC_TABLES: Readonly<Record<string, SyncTableDef>> = {
  household: { scope: 'id', push: false },
  member: { scope: 'household_id', push: false },
  invite: { scope: 'household_id', push: false },
  activity: { scope: 'household_id', push: false },
  attachment: { scope: 'household_id', push: false },
  store_item_order: { scope: 'household_id', push: false },
  // Keyed by (household_id, from_unit, to_unit), no id and no deleted_at: pulled like any table, written by clients
  // through the Supabase SDK (a settings screen, SPEC §7), never an upsert mutation.
  unit_conversion: { scope: 'household_id', push: false },
  // Pull-only: members write it only through a `delta` mutation on pantry_item (push.ts), never an upsert.
  pantry_movement: { scope: 'household_id', push: false },
  // The inbox (PANT-16). Pulled as the caller, so RLS (notification_self) returns only their own rows. A client may only
  // mark a notice read: a push naming any other column is rejected, and an upsert for an unknown id cannot insert (NOT NULL).
  notification: { scope: 'household_id', push: true, columns: ['read_at'], deletable: false },
  store: { scope: 'household_id', push: true, columns: ['name', 'deleted_at'] },
  shopping_list: {
    scope: 'household_id',
    push: true,
    columns: ['name', 'store_id', 'is_template', 'archived_at', 'deleted_at'],
  },
  list_item: {
    scope: 'household_id',
    push: true,
    columns: [
      'list_id', 'name', 'quantity', 'unit', 'note', 'barcode', 'checked', 'checked_at', 'checked_by',
      'manual_position', 'source', 'pantry_item_id', 'maint_task_id', 'created_by', 'deleted_at',
    ],
  },
  // Clients must send name_key for this table only (no name column; a trigger normalises it).
  item_price: {
    scope: 'household_id',
    push: true,
    columns: ['store_id', 'name_key', 'price', 'seen_at', 'deleted_at'],
  },
  location: { scope: 'household_id', push: true, columns: ['name', 'kind', 'deleted_at'] },
  category: { scope: 'household_id', push: true, columns: ['name', 'default_shelf_days', 'deleted_at'] },
  recipe: { scope: 'household_id', push: true, columns: ['name', 'instructions', 'deleted_at'] },
  // MAINT-01: the house profile. Any member writes it; the module flag is the X7 story's.
  house: { scope: 'household_id', push: true, columns: ['name', 'address', 'build_year', 'notes', 'deleted_at'] },
  // MAINT-03 / MAINT-09: tasks and contractors. Any member writes them; the module flag is X7's. The roll of next_due on
  // completion is POST /tasks/{id}/done; a task a client edits here carries whatever next_due the client computed.
  maint_task: {
    scope: 'household_id',
    push: true,
    columns: ['house_id', 'asset_id', 'title', 'description', 'rrule', 'next_due', 'assigned_to', 'season', 'deleted_at'],
  },
  contractor: { scope: 'household_id', push: true, columns: ['name', 'trade', 'phone', 'email', 'notes', 'deleted_at'] },
  // name_key is generated, so a client never sends it.
  recipe_ingredient: {
    scope: 'household_id',
    push: true,
    columns: ['recipe_id', 'name', 'quantity', 'unit', 'deleted_at'],
  },
  // No quantity: members cannot write it (column privilege, SPEC §5), so a push naming it is rejected as an
  // unknown column. Pull still returns it. Keep this list equal to the column grant in PANT-02_pantry_item.sql.
  pantry_item: {
    scope: 'household_id',
    push: true,
    columns: [
      'location_id', 'category_id', 'name', 'unit', 'low_threshold', 'auto_add', 'barcode', 'added_at',
      'expires_at', 'note', 'deleted_at',
    ],
  },
};

export type ModuleName = 'shopping' | 'pantry' | 'maintenance';

// The module each table belongs to (SPEC §9 X7). A push naming a table of a module the household has switched off is rejected
// with module_disabled; the rest of the batch still applies. Tables absent here are core (household, member, invite, activity,
// attachment, notification) and are never rejected for a module. A later `-db` story that adds a module table lists it here.
export const TABLE_MODULE: Readonly<Record<string, ModuleName>> = {
  store: 'shopping',
  shopping_list: 'shopping',
  list_item: 'shopping',
  item_price: 'shopping',
  store_item_order: 'shopping',
  location: 'pantry',
  category: 'pantry',
  recipe: 'pantry',
  recipe_ingredient: 'pantry',
  pantry_item: 'pantry',
  pantry_movement: 'pantry',
  unit_conversion: 'pantry',
  house: 'maintenance',
  asset: 'maintenance',
  contractor: 'maintenance',
  maint_task: 'maintenance',
  maint_log: 'maintenance',
  task_consumable: 'maintenance',
  checklist_template: 'maintenance',
  checklist_template_item: 'maintenance',
};
