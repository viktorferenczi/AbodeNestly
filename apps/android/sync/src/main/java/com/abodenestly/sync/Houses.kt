package com.abodenestly.sync

/** One live house (MAINT-01). Local projection of the `house` row, not a contract entity. */
data class HouseRecord(
    val id: String,
    val name: String,
    val address: String? = null,
    val buildYear: Int? = null,
    val notes: String? = null,
)
