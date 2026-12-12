package com.abodenestly.sync

/** One live maintenance task (MAINT-03). Local projection of the `maint_task` row, not a contract entity. [nextDue] is `YYYY-MM-DD`; [rrule] is RFC 5545, null for a one-off. */
data class TaskRecord(
    val id: String,
    val title: String,
    val description: String? = null,
    val assetId: String? = null,
    val rrule: String? = null,
    val nextDue: String? = null,
)
