// Route table that `scripts/openapi.ts` turns into docs/openapi.yaml (SPEC §7).
// Schemas here must mirror the types in types.ts.

type JsonSchemaType = 'object' | 'string' | 'number' | 'integer' | 'boolean' | 'array' | 'null';

export type JsonSchema = {
  type?: JsonSchemaType | JsonSchemaType[];
  format?: 'uuid' | 'date-time' | 'date';
  properties?: Record<string, JsonSchema>;
  required?: string[];
  const?: string | number | boolean;
  enum?: string[];
  items?: JsonSchema;
  additionalProperties?: JsonSchema;
};

export type Route = {
  method: 'get' | 'post' | 'patch' | 'delete';
  path: string;
  summary: string;
  public: boolean;
  query?: Array<{ name: string; schema: JsonSchema; required: boolean }>;
  requestBody?: { schemaName: string; schema: JsonSchema };
  // A `schemaName` that already exists in `componentSchemas` is referenced, not redefined.
  // Only 204 may omit the body schema, so a 200/201 can never publish without one.
  response:
    | { status: 204; schemaName?: undefined; schema?: undefined }
    // A binary body (a PDF): documented by its media type, with no JSON schema.
    | { status: 200; contentType: string; schemaName?: undefined; schema?: undefined }
    | { status: number; schemaName: string; schema?: JsonSchema };
};

// Path parameter names, derived from the `{name}` segments of a route path.
export const pathParams = (path: string): string[] =>
  [...path.matchAll(/\{(\w+)\}/g)].map((m) => m[1]!);

const uuid: JsonSchema = { type: 'string', format: 'uuid' };
const dateTime: JsonSchema = { type: 'string', format: 'date-time' };
const nullableDateTime: JsonSchema = { type: ['string', 'null'], format: 'date-time' };

const maintTaskSchema: JsonSchema = {
  type: 'object',
  properties: {
    id: uuid,
    household_id: uuid,
    house_id: { type: ['string', 'null'], format: 'uuid' },
    asset_id: { type: ['string', 'null'], format: 'uuid' },
    title: { type: 'string' },
    description: { type: ['string', 'null'] },
    rrule: { type: ['string', 'null'] },
    next_due: { type: ['string', 'null'], format: 'date' },
    assigned_to: { type: ['string', 'null'], format: 'uuid' },
    season: { type: ['string', 'null'], enum: ['spring', 'summer', 'autumn', 'winter'] },
    created_at: dateTime,
    updated_at: dateTime,
    deleted_at: nullableDateTime,
    sync_seq: { type: 'integer' },
  },
  required: [
    'id', 'household_id', 'house_id', 'asset_id', 'title', 'description', 'rrule', 'next_due', 'assigned_to', 'season',
    'created_at', 'updated_at', 'deleted_at', 'sync_seq',
  ],
};

const maintLogSchema: JsonSchema = {
  type: 'object',
  properties: {
    id: uuid,
    household_id: uuid,
    task_id: { type: ['string', 'null'], format: 'uuid' },
    asset_id: { type: ['string', 'null'], format: 'uuid' },
    done_at: { type: 'string', format: 'date' },
    done_by: { type: ['string', 'null'], format: 'uuid' },
    contractor_id: { type: ['string', 'null'], format: 'uuid' },
    cost: { type: ['number', 'null'] },
    notes: { type: ['string', 'null'] },
    created_at: dateTime,
    updated_at: dateTime,
    deleted_at: nullableDateTime,
    sync_seq: { type: 'integer' },
  },
  required: [
    'id', 'household_id', 'task_id', 'asset_id', 'done_at', 'done_by', 'contractor_id', 'cost', 'notes',
    'created_at', 'updated_at', 'deleted_at', 'sync_seq',
  ],
};

export const routes: Route[] = [
  {
    method: 'get',
    path: '/sync',
    summary: 'Pull changes since a cursor',
    public: false,
    query: [
      { name: 'household_id', schema: uuid, required: true },
      { name: 'since', schema: { type: 'integer' }, required: false },
      { name: 'limit', schema: { type: 'integer' }, required: false },
    ],
    response: {
      status: 200,
      schemaName: 'SyncPullResponse',
      schema: {
        type: 'object',
        properties: {
          cursor: { type: 'integer' },
          has_more: { type: 'boolean' },
          changes: { type: 'object', additionalProperties: { type: 'array', items: { type: 'object' } } },
        },
        required: ['cursor', 'has_more', 'changes'],
      },
    },
  },
  {
    method: 'post',
    path: '/sync',
    summary: 'Push outbox mutations',
    public: false,
    requestBody: {
      schemaName: 'SyncPushRequest',
      schema: {
        type: 'object',
        properties: {
          household_id: uuid,
          mutations: { type: 'array', items: { type: 'object' } },
        },
        required: ['household_id', 'mutations'],
      },
    },
    response: {
      status: 200,
      schemaName: 'SyncPushResponse',
      schema: {
        type: 'object',
        properties: {
          applied: { type: 'array', items: uuid },
          rejected: {
            type: 'array',
            items: {
              type: 'object',
              properties: {
                id: uuid,
                reason: { type: 'string', enum: ['rls_denied', 'validation', 'unknown_table', 'module_disabled'] },
                detail: { type: 'string' },
              },
              required: ['id', 'reason', 'detail'],
            },
          },
        },
        required: ['applied', 'rejected'],
      },
    },
  },
  {
    method: 'get',
    path: '/health',
    summary: 'Liveness',
    public: true,
    response: {
      status: 200,
      schemaName: 'HealthResponse',
      schema: {
        type: 'object',
        properties: { ok: { type: 'boolean', const: true } },
        required: ['ok'],
      },
    },
  },
  {
    method: 'post',
    path: '/households',
    summary: 'Create household with defaults',
    public: false,
    requestBody: {
      schemaName: 'CreateHouseholdRequest',
      schema: {
        type: 'object',
        properties: { name: { type: 'string' } },
        required: ['name'],
      },
    },
    response: { status: 201, schemaName: 'Household' },
  },
  {
    method: 'post',
    path: '/households/{id}/invites',
    summary: 'Create an invite code',
    public: false,
    requestBody: {
      schemaName: 'CreateInviteRequest',
      schema: {
        type: 'object',
        properties: {
          role: { type: 'string', enum: ['owner', 'member'] },
          expires_in_days: { type: 'integer' },
          max_uses: { type: 'integer' },
        },
        required: [],
      },
    },
    response: { status: 201, schemaName: 'Invite' },
  },
  {
    method: 'patch',
    path: '/households/{id}/modules',
    summary: 'Toggle modules (owner)',
    public: false,
    requestBody: {
      schemaName: 'UpdateModulesRequest',
      schema: {
        type: 'object',
        properties: {
          shopping: { type: 'boolean' },
          pantry: { type: 'boolean' },
          maintenance: { type: 'boolean' },
        },
        required: [],
      },
    },
    response: { status: 200, schemaName: 'Household' },
  },
  {
    method: 'post',
    path: '/invites/{code}/accept',
    summary: 'Join a household with an invite code',
    public: false,
    response: {
      status: 200,
      schemaName: 'AcceptInviteResponse',
      schema: {
        type: 'object',
        properties: { household_id: { type: 'string', format: 'uuid' } },
        required: ['household_id'],
      },
    },
  },
  {
    method: 'post',
    path: '/attachments/sign',
    summary: 'Signed upload URL for an attachment',
    public: false,
    requestBody: {
      schemaName: 'SignAttachmentRequest',
      schema: {
        type: 'object',
        properties: {
          household_id: uuid,
          entity: { type: 'string', enum: ['pantry_item', 'asset', 'maint_log'] },
          entity_id: uuid,
          filename: { type: 'string' },
          mime: { type: 'string' },
          size: { type: 'integer' },
        },
        required: ['household_id', 'entity', 'entity_id', 'filename', 'mime', 'size'],
      },
    },
    response: {
      status: 201,
      schemaName: 'SignAttachmentResponse',
      schema: {
        type: 'object',
        properties: { attachment_id: uuid, upload_url: { type: 'string' }, storage_path: { type: 'string' } },
        required: ['attachment_id', 'upload_url', 'storage_path'],
      },
    },
  },
  {
    method: 'post',
    path: '/lists/{id}/share',
    summary: 'Create or rotate the read-only share link',
    public: false,
    response: {
      status: 200,
      schemaName: 'ShareLinkResponse',
      schema: {
        type: 'object',
        properties: { url: { type: 'string' } },
        required: ['url'],
      },
    },
  },
  {
    method: 'delete',
    path: '/lists/{id}/share',
    summary: 'Revoke the share link',
    public: false,
    response: { status: 204 },
  },
  {
    method: 'post',
    path: '/tasks/{id}/consumables-to-list',
    summary: "Put a maintenance task's consumables on a shopping list",
    public: false,
    requestBody: {
      schemaName: 'ConsumablesToListRequest',
      schema: { type: 'object', properties: { list_id: uuid }, required: ['list_id'] },
    },
    response: {
      status: 200,
      schemaName: 'ConsumablesToListResponse',
      schema: {
        type: 'array',
        items: {
          type: 'object',
          properties: {
            id: uuid,
            household_id: uuid,
            list_id: uuid,
            name: { type: 'string' },
            name_key: { type: 'string' },
            quantity: { type: ['number', 'null'] },
            unit: { type: ['string', 'null'] },
            note: { type: ['string', 'null'] },
            barcode: { type: ['string', 'null'] },
            checked: { type: 'boolean' },
            checked_at: nullableDateTime,
            checked_by: { type: ['string', 'null'], format: 'uuid' },
            manual_position: { type: ['integer', 'null'] },
            source: { type: 'string', enum: ['manual', 'pantry', 'maintenance', 'template', 'recipe'] },
            pantry_item_id: { type: ['string', 'null'], format: 'uuid' },
            maint_task_id: { type: ['string', 'null'], format: 'uuid' },
            created_by: { type: ['string', 'null'], format: 'uuid' },
            created_at: dateTime,
            updated_at: dateTime,
            deleted_at: nullableDateTime,
            sync_seq: { type: 'integer' },
          },
          required: [
            'id', 'household_id', 'list_id', 'name', 'name_key', 'quantity', 'unit', 'note', 'barcode', 'checked',
            'checked_at', 'checked_by', 'manual_position', 'source', 'pantry_item_id', 'maint_task_id', 'created_by',
            'created_at', 'updated_at', 'deleted_at', 'sync_seq',
          ],
        },
      },
    },
  },
  {
    method: 'post',
    path: '/tasks/{id}/done',
    summary: 'Mark a maintenance task done: writes the log and rolls next_due of a recurring task',
    public: false,
    requestBody: {
      schemaName: 'MaintLogInput',
      schema: {
        type: 'object',
        properties: {
          done_at: { type: 'string', format: 'date' },
          done_by: { type: ['string', 'null'], format: 'uuid' },
          contractor_id: { type: ['string', 'null'], format: 'uuid' },
          cost: { type: ['number', 'null'] },
          notes: { type: ['string', 'null'] },
        },
        required: ['done_at'],
      },
    },
    response: {
      status: 200,
      schemaName: 'DoneTaskResponse',
      schema: {
        type: 'object',
        properties: { log: maintLogSchema, task: maintTaskSchema },
        required: ['log', 'task'],
      },
    },
  },
  {
    method: 'post',
    path: '/templates/{id}/apply',
    summary: 'Create a task per item of a checklist template',
    public: false,
    requestBody: {
      schemaName: 'ApplyTemplateRequest',
      schema: { type: 'object', properties: { house_id: uuid, household_id: uuid } },
    },
    response: {
      status: 200,
      schemaName: 'ApplyTemplateResponse',
      schema: { type: 'array', items: maintTaskSchema },
    },
  },
  {
    method: 'get',
    path: '/export/maintenance.pdf',
    summary: 'Export the maintenance log as a PDF',
    public: false,
    query: [
      { name: 'household_id', schema: uuid, required: true },
      { name: 'from', schema: { type: 'string', format: 'date' }, required: false },
      { name: 'to', schema: { type: 'string', format: 'date' }, required: false },
    ],
    response: { status: 200, contentType: 'application/pdf' },
  },
  {
    method: 'get',
    path: '/reports/maintenance-costs',
    summary: 'What upkeep cost in a year, per asset and per month',
    public: false,
    query: [
      { name: 'household_id', schema: uuid, required: true },
      { name: 'year', schema: { type: 'integer' }, required: false },
      { name: 'asset_id', schema: uuid, required: false },
    ],
    response: {
      status: 200,
      schemaName: 'CostReport',
      schema: {
        type: 'object',
        properties: {
          year: { type: 'integer' },
          total: { type: 'number' },
          currency: { type: 'string' },
          by_asset: {
            type: 'array',
            items: {
              type: 'object',
              properties: {
                asset_id: { type: ['string', 'null'], format: 'uuid' },
                asset_name: { type: 'string' },
                total: { type: 'number' },
              },
              required: ['asset_id', 'asset_name', 'total'],
            },
          },
          by_month: {
            type: 'array',
            items: {
              type: 'object',
              properties: { month: { type: 'integer' }, total: { type: 'number' } },
              required: ['month', 'total'],
            },
          },
        },
        required: ['year', 'total', 'currency', 'by_asset', 'by_month'],
      },
    },
  },
  {
    method: 'get',
    path: '/pantry/can-make',
    summary: 'Recipes whose ingredients are all in stock',
    public: false,
    query: [{ name: 'household_id', schema: uuid, required: true }],
    response: {
      status: 200,
      schemaName: 'CanMakeResponse',
      schema: {
        type: 'array',
        items: {
          type: 'object',
          properties: {
            id: { type: 'string', format: 'uuid' },
            household_id: { type: 'string', format: 'uuid' },
            name: { type: 'string' },
            instructions: { type: ['string', 'null'] },
            created_at: { type: 'string', format: 'date-time' },
            updated_at: { type: 'string', format: 'date-time' },
            deleted_at: { type: ['string', 'null'], format: 'date-time' },
            sync_seq: { type: 'integer' },
          },
          required: ['id', 'household_id', 'name', 'instructions', 'created_at', 'updated_at', 'deleted_at', 'sync_seq'],
        },
      },
    },
  },
  {
    method: 'get',
    path: '/pantry/usage',
    summary: 'Average weekly consumption per pantry item',
    public: false,
    query: [{ name: 'household_id', schema: uuid, required: true }],
    response: {
      status: 200,
      schemaName: 'UsageStatsResponse',
      schema: {
        type: 'array',
        items: {
          type: 'object',
          properties: {
            name_key: { type: 'string' },
            name: { type: 'string' },
            unit: { type: ['string', 'null'] },
            per_week: { type: 'number' },
            last_restocked: { type: ['string', 'null'], format: 'date' },
          },
          required: ['name_key', 'name', 'unit', 'per_week', 'last_restocked'],
        },
      },
    },
  },
  {
    method: 'get',
    path: '/shared/{token}',
    summary: 'Read-only list view for a share link',
    public: true,
    response: {
      status: 200,
      schemaName: 'SharedListResponse',
      schema: {
        type: 'object',
        properties: {
          list: { type: 'object', properties: { name: { type: 'string' } }, required: ['name'] },
          items: {
            type: 'array',
            items: {
              type: 'object',
              properties: { name: { type: 'string' }, quantity: { type: ['number', 'null'] } },
              required: ['name', 'quantity'],
            },
          },
        },
        required: ['list', 'items'],
      },
    },
  },
  {
    method: 'get',
    path: '/products/{barcode}',
    summary: 'Barcode lookup (cache → Open Food Facts)',
    public: false,
    response: { status: 200, schemaName: 'Product' },
  },
  {
    method: 'delete',
    path: '/households/{id}/members/{user_id}',
    summary: 'Remove a member or leave',
    public: false,
    response: { status: 204 },
  },
  {
    method: 'post',
    path: '/devices',
    summary: 'Register this install for push notifications',
    public: false,
    requestBody: {
      schemaName: 'RegisterDeviceRequest',
      schema: {
        type: 'object',
        properties: { platform: { type: 'string', enum: ['ios', 'android', 'web'] }, token: { type: 'string' } },
        required: ['platform', 'token'],
      },
    },
    response: { status: 204 },
  },
  {
    method: 'delete',
    path: '/devices/{token}',
    summary: 'Unregister a push token',
    public: false,
    response: { status: 204 },
  },
  {
    method: 'post',
    path: '/internal/cron/deliver-notifications',
    summary: 'Send unsent notifications (Vercel cron; header x-cron-secret)',
    public: true,
    response: {
      status: 200,
      schemaName: 'DeliverNotificationsResponse',
      schema: { type: 'object', properties: { sent: { type: 'integer' } }, required: ['sent'] },
    },
  },
];


/**
 * Component schemas for shared entities in types.ts (SPEC §8); Swift/Kotlin models are generated from these.
  */
export const componentSchemas: Record<string, JsonSchema> = {
  Household: {
    type: 'object',
    properties: {
      id: uuid,
      name: { type: 'string' },
      created_by: uuid,
      module_shopping: { type: 'boolean' },
      module_pantry: { type: 'boolean' },
      module_maintenance: { type: 'boolean' },
      currency: { type: 'string' },
      created_at: dateTime,
      updated_at: dateTime,
      deleted_at: nullableDateTime,
      sync_seq: { type: 'integer' },
    },
    required: [
      'id', 'name', 'created_by', 'module_shopping', 'module_pantry', 'module_maintenance',
      'currency', 'created_at', 'updated_at', 'deleted_at', 'sync_seq',
    ],
  },
  Invite: {
    type: 'object',
    properties: {
      id: uuid,
      household_id: uuid,
      code: { type: 'string' },
      role: { type: 'string', enum: ['owner', 'member'] },
      created_by: uuid,
      expires_at: dateTime,
      max_uses: { type: 'integer' },
      uses: { type: 'integer' },
      created_at: dateTime,
      updated_at: dateTime,
      deleted_at: nullableDateTime,
      sync_seq: { type: 'integer' },
    },
    required: [
      'id', 'household_id', 'code', 'role', 'created_by', 'expires_at', 'max_uses', 'uses',
      'created_at', 'updated_at', 'deleted_at', 'sync_seq',
    ],
  },
  Activity: {
    type: 'object',
    properties: {
      id: uuid,
      household_id: uuid,
      actor_id: { type: ['string', 'null'], format: 'uuid' },
      module: { type: 'string', enum: ['shopping', 'pantry', 'maintenance', 'core'] },
      entity: { type: 'string' },
      entity_id: uuid,
      action: { type: 'string' },
      summary: { type: 'string' },
      created_at: dateTime,
      updated_at: dateTime,
      deleted_at: nullableDateTime,
      sync_seq: { type: 'integer' },
    },
    required: [
      'id', 'household_id', 'actor_id', 'module', 'entity', 'entity_id', 'action', 'summary',
      'created_at', 'updated_at', 'deleted_at', 'sync_seq',
    ],
  },
  Profile: {
    type: 'object',
    properties: {
      id: uuid,
      display_name: { type: 'string' },
      avatar_path: { type: ['string', 'null'] },
      created_at: dateTime,
      updated_at: dateTime,
    },
    required: ['id', 'display_name', 'avatar_path', 'created_at', 'updated_at'],
  },
  Member: {
    type: 'object',
    properties: {
      household_id: uuid,
      user_id: uuid,
      role: { type: 'string', enum: ['owner', 'member'] },
      joined_at: dateTime,
      left_at: nullableDateTime,
      updated_at: dateTime,
      sync_seq: { type: 'integer' },
    },
    required: ['household_id', 'user_id', 'role', 'joined_at', 'left_at', 'updated_at', 'sync_seq'],
  },
  Product: {
    type: 'object',
    properties: {
      barcode: { type: 'string' },
      name: { type: 'string' },
      brand: { type: ['string', 'null'] },
      category: { type: ['string', 'null'] },
      image_url: { type: ['string', 'null'] },
      default_unit: { type: ['string', 'null'] },
    },
    required: ['barcode', 'name', 'brand', 'category', 'image_url', 'default_unit'],
  },
  Attachment: {
    type: 'object',
    properties: {
      id: uuid,
      household_id: uuid,
      entity: { type: 'string' },
      entity_id: uuid,
      storage_path: { type: 'string' },
      mime: { type: 'string' },
      size_bytes: { type: 'integer' },
      created_by: { type: ['string', 'null'], format: 'uuid' },
      created_at: dateTime,
      updated_at: dateTime,
      deleted_at: nullableDateTime,
      sync_seq: { type: 'integer' },
    },
    required: [
      'id', 'household_id', 'entity', 'entity_id', 'storage_path', 'mime', 'size_bytes', 'created_by',
      'created_at', 'updated_at', 'deleted_at', 'sync_seq',
    ],
  },
};
