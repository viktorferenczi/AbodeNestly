package com.abodenestly.sync

/** One live contractor (MAINT-09). Local projection of the `contractor` row, not a contract entity. */
data class ContractorRecord(
    val id: String,
    val name: String,
    val trade: String? = null,
    val phone: String? = null,
    val email: String? = null,
    val notes: String? = null,
)
