package com.fsaint.androidagent.runtime

import com.fsaint.androidagent.policy.RemoteToolDefinition
import kotlinx.serialization.json.*

/** Explicit contracts for DarkLordApplication's handlers; unknown resources are never advertised. */
object PhoneToolContracts {
    private data class Contract(val definition: RemoteToolDefinition, val readOnly: Boolean)
    private val contracts = buildMap {
        fun tool(id: String, purpose: String, readOnly: Boolean = false, required: List<String> = emptyList(),
            properties: Map<String, JsonObject> = emptyMap(), constraints: JsonObject = JsonObject(emptyMap())) {
            val schema = buildJsonObject {
                put("type", "object")
                put("properties", JsonObject(properties))
                put("required", JsonArray(required.map(::JsonPrimitive)))
                put("additionalProperties", false)
                constraints.forEach { (key, value) -> put(key, value) }
            }
            check(put(id, Contract(RemoteToolDefinition(id.replace('.', '_'), purpose, schema.toString()), readOnly)) == null)
        }
        val artifactId = text("Artifact id from the photo label or an earlier tool result, e.g. artifact_1234.")
        val cameraId = text("Camera id returned by camera.list. Omit to use the default camera.")
        val sampleRate = buildJsonObject {
            put("type", "integer"); put("description", "PCM sample rate in Hz. Defaults to 16000.")
            put("enum", JsonArray(listOf(8000, 16000, 44100, 48000).map(::JsonPrimitive))); put("default", 16000)
        }
        val scriptName = buildJsonObject {
            put("type", "string"); put("description", "Saved script name, without .py."); put("pattern", "[A-Za-z0-9_-]{1,64}")
        }
        val code = text("Python source to execute. Print the computed answer. Access phone tools with dark_lord.call_tool(name, arguments); create binary outputs with dark_lord.artifact_create(bytes, mime_type).", 131072)
        val arguments = text("Optional JSON-encoded input decoded into the script variable arguments (default {}). A non-JSON string becomes {value: input}.")
        val jobId = text("Job id returned by jobs.start or jobs.list.")
        val jobType = choice("Background task type.", "audio", "video", "python")
        val target = linkedMapOf(
            "packageName" to text("Exact Android package name, obtainable with apps.list."),
            "viewId" to text("Exact target view resource id. Supply at least one of viewId, text or contentDescription."),
            "text" to text("Exact visible text identifying the target node."),
            "contentDescription" to text("Exact accessibility description identifying the target node."),
        )
        val targetConstraints = alternatives("viewId", "text", "contentDescription")

        tool("device.battery", "Read the phone's current battery percentage as an integer.", true)
        tool("sms.reply", "Send an SMS text to the specified phone number. This sends a real message; select an optional SIM subscription when needed.", required = listOf("number", "message"), properties = mapOf(
            "number" to text("Destination phone number, preferably international E.164 format."),
            "message" to text("SMS message body to send."), "subscriptionId" to integer("Optional Android SIM subscription id.")))
        tool("apps.list", "List installed launchable applications with package names and labels.", true)
        tool("apps.launch", "Launch an installed application by its exact package name; discover names with apps.list.", required = listOf("packageName"), properties = mapOf("packageName" to target.getValue("packageName")))
        tool("accessibility.status", "Read whether the phone accessibility service is enabled and connected.", true)
        tool("accessibility.inspect", "Inspect one explicitly identified node in a specified app. Requires packageName and at least one exact node selector; ambiguous targets are rejected.", true,
            listOf("packageName"), target, targetConstraints)
        tool("accessibility.action", "Click, focus or set text on one explicitly identified app node. Requires packageName and at least one exact node selector; SET_TEXT also requires value.",
            required = listOf("packageName", "action"), properties = target + mapOf(
                "action" to choice("Action to perform on the selected node.", "CLICK", "FOCUS", "SET_TEXT"),
                "value" to text("Replacement text, required for SET_TEXT.")),
            constraints = JsonObject(targetConstraints + conditionalRequired("action", "SET_TEXT", "value")))
        tool("screen.capture", "Capture the current screen as JPEG after Android screen capture consent; returns image bytes and dimensions.", properties = imageLimits(1080, 2400, 2_000_000, 2160, 4320, 4_000_000))
        tool("camera.list", "List available camera ids, lens directions and supported camera capabilities.", true)
        tool("camera.capture", "Capture a still JPEG photo and save it as an artifact. Returns an artifact id for analysis or delivery.", properties = mapOf("cameraId" to cameraId) + imageLimits(1920, 1080, 4_000_000, 4096, 4096, 8_000_000))
        tool("camera.startVideo", "Start bounded MP4 video recording with exclusive media access. Call camera.stopVideo to finish and get the video artifact; prefer jobs.start with type video, which keeps recording while the phone is locked and can send the result.", properties = mapOf("cameraId" to cameraId) + imageLimits(1280, 720, 45_000_000, 4096, 4096, 48_000_000) + mapOf("maxDurationMs" to integer("Maximum video duration in milliseconds.", 1, 600000, 60000)))
        tool("camera.stopVideo", "Stop the active direct video recording and save it as an artifact; returns the artifact id. Does not stop a background job.")
        tool("camera.setTorch", "Enable or disable the flashlight for a specific camera id from camera.list.", required = listOf("cameraId", "enabled"), properties = mapOf("cameraId" to text("Exact camera id from camera.list."), "enabled" to boolean("True turns the flashlight on; false turns it off.")))
        tool("microphone.record", "Record a short microphone clip and save it as an audio/wav artifact. Returns an artifact id.", properties = mapOf("durationMs" to integer("Recording duration in milliseconds.", 100, 10000, 3000), "sampleRateHz" to sampleRate, "maxBytes" to integer("Maximum PCM bytes before WAV encoding.", 8000, 1000000, 320000)))
        tool("microphone.start", "Start direct microphone recording with exclusive media access. Call microphone.stop to obtain PCM audio; prefer jobs.start with type audio for anything longer than 10 seconds.", properties = mapOf("sampleRateHz" to sampleRate, "maxBytes" to integer("Maximum captured PCM bytes.", 1, 1000000, 320000)))
        tool("microphone.stop", "Stop the active direct microphone recording and return the captured PCM clip; does not stop a background job.")
        tool("microphone.level", "Read the microphone input level while a recording is active.", true)
        tool("audio.play", "Play base64-encoded signed 16-bit little-endian PCM samples on the phone.", required = listOf("pcmBase64"), properties = mapOf("pcmBase64" to text("Base64 encoded raw PCM S16LE audio bytes, without a WAV header."), "sampleRateHz" to sampleRate, "channelCount" to integer("Number of interleaved PCM channels.", 1, 2, 1)))
        tool("audio.stop", "Stop audio playback currently owned by the phone audio capability.")
        tool("audio.volume", "Read current normalized media volume when level is omitted, or set media volume when level is supplied.", properties = mapOf("level" to buildJsonObject { put("type", "number"); put("description", "Optional media volume from 0 (silent) to 1 (maximum)."); put("minimum", 0); put("maximum", 1) }))
        tool("audio.outputDevices", "List available audio output devices with ids usable by audio.setOutputDevice.", true)
        tool("audio.setOutputDevice", "Select an audio output device by its integer id from audio.outputDevices.", required = listOf("deviceId"), properties = mapOf("deviceId" to integer("Audio output device id from audio.outputDevices.")))
        tool("bluetooth.status", "Read Bluetooth support and enabled state on the phone.", true)
        tool("bluetooth.devices", "List paired Bluetooth device names and addresses when permission is granted. Connection state is not measured by this adapter.", true)
        tool("wifi.status", "Read whether Wi-Fi is enabled and connected. The current adapter does not return the network SSID.", true)
        tool("wifi.scan", "Request a Wi-Fi scan and return the currently available scan results, which may be cached. Requires location permission, location enabled and Wi-Fi enabled.", true)
        tool("location.status", "Read location provider availability and the last known location when permitted; does not request a fresh position. Use location.current for where the phone is now.", true)
        tool("location.current", "Find where the phone is now: coordinates, accuracy in meters, and a map link. Can take up to 30 seconds. When fresh is false this is the last known position; say how old it is.", true)
        tool("sensors.list", "List up to 100 available phone sensors and their descriptions. Use sensors.read for actual values.", true)
        tool("sensors.read", "Read live values from one phone sensor, with units. Returns latest, average, min and max per axis. Use compass for heading, hinge_angle for how far the phone is folded, light for room brightness, pressure for barometric pressure, accelerometer for movement.", true, listOf("sensor"), mapOf(
            "sensor" to choice("Sensor to read.", "accelerometer", "gyroscope", "magnetometer", "gravity", "linear_acceleration", "compass", "light", "pressure", "proximity", "step_counter", "hinge_angle", "ambient_temperature", "relative_humidity"),
            "durationMs" to integer("How long to sample. Use longer to observe movement or change.", 100, 30000, 1000)))
        tool("nfc.status", "Read whether NFC is supported and enabled on the phone.", true)
        tool("usb.status", "Read USB host status and the count of attached USB devices, capped at 100; does not return individual device details.", true)
        tool("contacts.list", "Read up to 100 contacts accessible to the app when contacts permission is granted.", true)
        tool("files.list", "List up to 100 files and directories in Dark Lord's private app files directory, with names and sizes; does not list general phone storage.", true)
        tool("browser.open", "Fetch an HTTPS page, including query URLs, and return readable text and links. Follows bounded HTTPS redirects; never submits forms.", true, listOf("url"), mapOf("url" to text("HTTPS URL to open")))
        tool("browser.search", "Search the public web for a text query and return readable search results and links. Open a result URL with browser.open to read the source.", true, listOf("query"), mapOf("query" to text("Search terms or question to find on the public web.")))
        tool("browser.read", "Read the page currently held by the browser without performing another network request.", true)
        tool("browser.back", "Return to the previous page in the browser's local navigation history.")
        tool("artifact.metadata", "Read the size, type, and creation time of a saved artifact by its artifact id.", true, listOf("artifactId"), mapOf("artifactId" to artifactId))
        tool("artifact.open", "Read the bytes of a saved artifact by its artifact id.", true, listOf("artifactId"), mapOf("artifactId" to artifactId))
        tool("python.exec", "Execute Python for computation, parsing and tool orchestration. Print output to return it; scripts may call authorized phone tools and create artifacts.", required = listOf("code"), properties = mapOf("code" to code, "arguments" to arguments))
        tool("python.save", "Save Python source in the phone workspace under a reusable script name; overwrites an existing script with that name.", required = listOf("name", "code"), properties = mapOf("name" to scriptName, "code" to code))
        tool("python.list", "List the names of saved Python scripts in the phone workspace.", true)
        tool("python.run", "Execute a previously saved Python script by name with optional input arguments. Scripts can call authorized phone tools and create artifacts.", required = listOf("name"), properties = mapOf("name" to scriptName, "arguments" to arguments))
        tool("python.delete", "Delete a saved Python script from the phone workspace by name.", required = listOf("name"), properties = mapOf("name" to scriptName))
        tool("jobs.start", "Start a background audio, video or Python job and return its jobId. Audio returns an M4A artifact and video an MP4 with sound. Set sendWhenDone to deliver the finished recording to the owner's Telegram automatically: then reply right away instead of polling. The result's delivery field says whether it can be sent. jobs.stop ends a recording early and keeps it.", required = listOf("type"), properties = mapOf(
            "type" to jobType, "durationMs" to integer("Optional duration in milliseconds: audio up to 3600000 (omitted records until jobs.stop, at most one hour), video up to 600000 (default 60000). When the owner gives no length and will say when to stop a video, use 600000.", 1, 3600000),
            "maxBytes" to integer("Maximum recording bytes. Omit it: the default fits the requested length into what Telegram accepts.", 1, 48000000),
            "sendWhenDone" to boolean("True sends the finished audio or video to the owner on Telegram. Use it whenever the owner wants to receive the recording."),
            "cameraId" to cameraId, "maxWidth" to integer("Video maximum width in pixels.", 1, 4096, 1280), "maxHeight" to integer("Video maximum height in pixels.", 1, 4096, 720), "code" to code, "arguments" to arguments),
            constraints = conditionalRequired("type", "python", "code"))
        tool("jobs.status", "Read a background job's actual status, progress, error and resulting artifact when available.", true, listOf("jobId"), mapOf("jobId" to jobId))
        tool("jobs.list", "List background jobs with status, progress and any resulting artifacts.", true)
        tool("jobs.stop", "Stop a background job, preserving a completed media artifact when possible. Supply jobId or select the latest active job of a type.", properties = mapOf("jobId" to jobId, "type" to jobType), constraints = alternatives("jobId", "type"))
        tool("jobs.cancel", "Cancel a background job by id and report the resulting status.", required = listOf("jobId"), properties = mapOf("jobId" to jobId))
        tool("telegram.send_photo", "Send a saved photo to the owner on Telegram. Works from any channel; the app chooses the destination chat. Pass the artifact id shown in the photo label (artifact_...), or omit it to send the photo captured in this request.", properties = mapOf("artifactId" to artifactId))
        tool("telegram.send_file", "Send any saved artifact (video, audio recording, photo, PDF, spreadsheet) to the owner on Telegram. Works from any channel; the app chooses the destination chat. Omit artifactId to send the file produced in this request.", properties = mapOf("artifactId" to artifactId))
    }

    val ids: Set<String> get() = contracts.keys
    fun definition(id: String): RemoteToolDefinition? = contracts[id]?.definition
    fun modelDefinition(id: String): RemoteToolDefinition? = definition(id)?.let(::forResponses)

    /**
     * Responses forbids certain constraints at the function-schema root even with strict=false.
     * Preserve the canonical schema for validation and state those constraints in the model's
     * description instead. This changes presentation only; phone/remote handlers still enforce inputs.
     */
    fun forResponses(definition: RemoteToolDefinition): RemoteToolDefinition {
        require(definition.inputSchema.toByteArray(Charsets.UTF_8).size <= 32 * 1024) { "Tool schema exceeds 32 KiB" }
        val schema = Json.parseToJsonElement(definition.inputSchema) as? JsonObject
            ?: throw IllegalArgumentException("Function input schema must be an object")
        require(schema["type"] == null || schema["type"] == JsonPrimitive("object")) { "Function inputs must have object type" }
        val unsupported = setOf("oneOf", "anyOf", "allOf", "enum", "const", "not")
        val constraints = JsonObject(schema.filterKeys { it in unsupported })
        val parameters = buildJsonObject {
            put("type", "object")
            schema.filterKeys { it !in unsupported }.forEach { (key, value) -> put(key, value) }
        }
        val description = if (constraints.isEmpty()) definition.description else
            "${definition.description}\nArgument constraints enforced by the tool (JSON Schema): $constraints"
        return definition.copy(description = description, inputSchema = parameters.toString())
    }
    /** Conservative for mixed read/write tools and all script/media execution. */
    fun isReadOnly(id: String): Boolean = contracts[id]?.readOnly == true
    /** Running it again after an interruption cannot repeat a side effect. Remote tools never qualify. */
    fun isSafeToRepeat(id: String): Boolean = isReadOnly(id) || id == MCP_SEARCH_TOOL || id == MCP_INVENTORY_TOOL
}

private fun text(description: String, maxLength: Int? = null) = buildJsonObject {
    put("type", "string"); put("description", description)
    maxLength?.let { put("maxLength", it) }
}
private fun integer(description: String, min: Int? = null, max: Int? = null, default: Int? = null) = buildJsonObject {
    put("type", "integer"); put("description", description)
    min?.let { put("minimum", it) }; max?.let { put("maximum", it) }; default?.let { put("default", it) }
}
private fun boolean(description: String) = buildJsonObject { put("type", "boolean"); put("description", description) }
private fun choice(description: String, vararg values: String) = buildJsonObject {
    put("type", "string"); put("description", description); put("enum", JsonArray(values.map(::JsonPrimitive)))
}
private fun imageLimits(width: Int, height: Int, bytes: Int, hardWidth: Int, hardHeight: Int, hardBytes: Int) = mapOf(
    "maxWidth" to integer("Maximum image width in pixels.", 1, hardWidth, width),
    "maxHeight" to integer("Maximum image height in pixels.", 1, hardHeight, height),
    "maxBytes" to integer("Maximum encoded output size in bytes.", 1, hardBytes, bytes),
)
private fun alternatives(vararg fields: String) = buildJsonObject {
    put("anyOf", buildJsonArray { fields.forEach { field -> add(buildJsonObject { put("required", JsonArray(listOf(JsonPrimitive(field)))) }) } })
}
private fun conditionalRequired(field: String, value: String, requiredField: String) = buildJsonObject {
    put("allOf", buildJsonArray { add(buildJsonObject {
        put("if", buildJsonObject { put("properties", buildJsonObject { put(field, buildJsonObject { put("const", value) }) }) })
        put("then", buildJsonObject { put("required", JsonArray(listOf(JsonPrimitive(requiredField)))) })
    }) })
}
