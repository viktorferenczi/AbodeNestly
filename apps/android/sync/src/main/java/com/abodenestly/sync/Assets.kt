package com.abodenestly.sync

/** One live asset (MAINT-02). Local projection of the `asset` row, not a contract entity. Dates are `YYYY-MM-DD`; the price is exact decimal text. */
data class AssetRecord(
    val id: String,
    val name: String,
    val kind: String? = null,
    val brand: String? = null,
    val model: String? = null,
    val serial: String? = null,
    val room: String? = null,
    val purchaseDate: String? = null,
    val purchasePrice: String? = null,
    val warrantyUntil: String? = null,
    val qrCode: String? = null,
    val notes: String? = null,
)
