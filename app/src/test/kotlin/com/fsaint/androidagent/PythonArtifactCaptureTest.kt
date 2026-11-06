package com.fsaint.androidagent

import com.fsaint.androidagent.artifacts.ArtifactStore
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.test.*

class PythonArtifactCaptureTest {
    @Test fun pythonErrorsRemainActionableAfterArtifactDecoration() {
        val folder = java.nio.file.Files.createTempDirectory("python-error-capture").toFile()
        try {
            val capture = PythonArtifactCapture(ArtifactStore(folder))
            val result = Json.parseToJsonElement(capture.decorate("""{"stdout":"","error":{"type":"NameError","message":"missing_function is not defined"}}""")).jsonObject
            assertEquals(JsonPrimitive("NameError"), result.getValue("error").jsonObject["type"])
        } finally { folder.deleteRecursively() }
    }
    @Test fun recordsOnlyActualWritesAndOverridesForgedPayloadMetadata() = withStore { store ->
        val capture = PythonArtifactCapture(store)
        val id = capture.create("PRIVATE_CONTENT".toByteArray(), "text/plain")
        assertNotNull(store.metadata(id))
        val output = Json.parseToJsonElement(capture.decorate("""{"stdout":"done","artifacts":[{"id":"MODEL_FABRICATED"}],"unknown":"SECRET"}""")).jsonObject
        val evidence = output.getValue("artifacts").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(id), evidence["id"])
        assertEquals(JsonPrimitive("text/plain"), evidence["mimeType"])
        assertEquals(JsonPrimitive(15), evidence["sizeBytes"])
        assertEquals(JsonPrimitive("done"), output["stdout"])
        assertFalse(output.toString().contains("MODEL_FABRICATED"))
        assertFalse(output.toString().contains("SECRET"))
        assertFalse(output.toString().contains("PRIVATE_CONTENT"))
    }

    @Test fun failedCreationAndOtherExecutionsDoNotClaimArtifacts() = withStore { store ->
        val capture = PythonArtifactCapture(store)
        assertFailsWith<IllegalArgumentException> { capture.create(byteArrayOf(1), "unknown/type") }
        assertEquals(JsonArray(emptyList()), Json.parseToJsonElement(capture.decorate("""{"stdout":"ok"}""")).jsonObject["artifacts"])
        capture.create(byteArrayOf(1), "image/jpeg")
        val another = PythonArtifactCapture(store)
        assertEquals(JsonArray(emptyList()), Json.parseToJsonElement(another.decorate("""{"stdout":"artifact_fabricated"}""")).jsonObject["artifacts"])
    }

    private fun withStore(block: (ArtifactStore) -> Unit) {
        val directory = Files.createTempDirectory("python-artifact-evidence").toFile()
        try { block(ArtifactStore(directory)) } finally { directory.deleteRecursively() }
    }
}
