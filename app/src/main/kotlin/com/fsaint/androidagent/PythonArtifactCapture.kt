package com.fsaint.androidagent

import com.fsaint.androidagent.artifacts.ArtifactMetadata
import com.fsaint.androidagent.artifacts.ArtifactStore
import kotlinx.serialization.json.*

/** Records artifacts actually written during one Python execution, independently of script stdout. */
internal class PythonArtifactCapture(private val store: ArtifactStore) {
    private val created = mutableListOf<ArtifactMetadata>()

    @Synchronized fun create(data: ByteArray, mimeType: String): String =
        store.store(data, mimeType).also(created::add).id

    @Synchronized fun decorate(payload: String): String {
        val output = Json.parseToJsonElement(payload).jsonObject
        val stdout = (output["stdout"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw IllegalArgumentException("Python result is missing stdout")
        return buildJsonObject {
            put("stdout", stdout)
            (output["error"] as? JsonObject)?.let { put("error", it) }
            // Ignore any artifact claims in the Python return value; only store writes count.
            put("artifacts", buildJsonArray { created.forEach { add(it.evidenceSummary()) } })
            if (stdout.isBlank() && created.isEmpty() && output["error"] == null) {
                put("notice", "The script completed without printed output or artifacts. Print computed values; use dark_lord.artifact_create(data_bytes, mime_type) for files. Assigned variables are not returned automatically.")
            }
        }.toString()
    }
}

internal fun ArtifactMetadata.evidenceSummary() = buildJsonObject {
    put("id", id); put("mimeType", mimeType); put("sizeBytes", sizeBytes)
}
