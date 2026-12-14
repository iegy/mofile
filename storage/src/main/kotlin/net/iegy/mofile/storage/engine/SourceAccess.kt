package net.iegy.mofile.storage.engine

import net.iegy.mofile.core.backend.StorageBackend
import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.Source

/** What the engines need from the source registry (lets JVM tests use local temp folders). */
interface SourceAccess {
    suspend fun source(id: String): Source?
    fun backendFor(source: Source): StorageBackend
    suspend fun accessOf(source: Source): AccessState
    fun writable(source: Source): Boolean
}
