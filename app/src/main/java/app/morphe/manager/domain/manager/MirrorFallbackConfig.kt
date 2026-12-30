/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.domain.manager

enum class ApkMirrorSite(val id: String, val label: String) {
    APKMIRROR("APKMIRROR", "APKMirror"),
    APKPURE("APKPURE", "APKPure"),
    UPTODOWN("UPTODOWN", "Uptodown");

    companion object {
        const val DEFAULT_ORDER = "APKMIRROR,APKPURE,UPTODOWN"

        fun parseOrder(raw: String): List<ApkMirrorSite> {
            val parsed = raw.split(',')
                .map { it.trim().uppercase() }
                .mapNotNull { id -> entries.firstOrNull { it.id == id } }
                .distinct()
            val missing = entries.filterNot { it in parsed }
            return parsed + missing
        }

        fun serialize(order: List<ApkMirrorSite>): String =
            order.distinct().joinToString(",") { it.id }

        fun moveUp(order: List<ApkMirrorSite>, site: ApkMirrorSite): List<ApkMirrorSite> {
            val idx = order.indexOf(site)
            if (idx <= 0) return order
            return order.toMutableList().apply {
                val prev = this[idx - 1]
                this[idx - 1] = site
                this[idx] = prev
            }
        }

        fun moveDown(order: List<ApkMirrorSite>, site: ApkMirrorSite): List<ApkMirrorSite> {
            val idx = order.indexOf(site)
            if (idx < 0 || idx >= order.lastIndex) return order
            return order.toMutableList().apply {
                val next = this[idx + 1]
                this[idx + 1] = site
                this[idx] = next
            }
        }
    }
}
