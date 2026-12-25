package com.hyperxr.diagnostics

import android.app.ActivityManager
import android.content.Context

object PhoneMemory {
    /** RAM the system reports, bytes (0 when it cannot be read). */
    fun totalBytes(context: Context): Long = runCatching {
        ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem
    }.getOrDefault(0L)
}
