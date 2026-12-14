package net.iegy.mofile.storage.backend

import net.iegy.mofile.core.backend.ErrorCode
import java.io.IOException

object IoErrors {
    fun map(e: IOException): ErrorCode {
        val m = (e.message ?: "").lowercase()
        return when {
            "enospc" in m || "no space" in m -> ErrorCode.NO_SPACE
            "eacces" in m || "permission" in m -> ErrorCode.ACCESS_DENIED
            "enoent" in m -> ErrorCode.NOT_FOUND
            else -> ErrorCode.IO
        }
    }
}
