package dev.tgclient

import android.os.Trace

internal inline fun <T> startupTrace(section: String, block: () -> T): T {
    Trace.beginSection(section)
    return try {
        block()
    } finally {
        Trace.endSection()
    }
}
