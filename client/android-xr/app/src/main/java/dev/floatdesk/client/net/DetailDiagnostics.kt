package dev.floatdesk.client.net

/** The resource overlay: whether it is shown, and one line for each computer. */
internal data class DetailDiagnostics
@JvmOverloads
constructor(
    val showOverlay: Boolean = true,
    val showResources: Boolean = false,
    val hostResources: String = "Host: waiting for telemetry",
    val localResources: String = "XR: measuring resources",
)

/** What one refresh of the overlay shows, together with how the picture is presented. */
internal data class DiagnosticSnapshot
@JvmOverloads
constructor(
    val state: DetailDiagnostics,
    val presentation: String,
    val sampling: String = "",
)
