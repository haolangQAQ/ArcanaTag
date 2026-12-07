package com.pictag.app

/**
 * System document pickers move the activity to STOP. While a picker is in flight
 * we must not lock the UI, otherwise the activity result would be dropped and the
 * import/export would be cancelled by the lock screen.
 */
object PickerGuard {
    @Volatile
    var active: Boolean = false
}
