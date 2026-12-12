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

/** One completed run of a task (MAINT-05). Local projection of the `maint_log` row. [doneAt] is `YYYY-MM-DD`; [cost] is canonical digit text. */
data class LogRecord(
    val id: String,
    val taskId: String,
    val assetId: String? = null,
    val doneAt: String,
    val doneBy: String? = null,
    val contractorId: String? = null,
    val cost: String? = null,
    val notes: String? = null,
)
