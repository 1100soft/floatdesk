// Finds the renderer that SceneCore runs inside this app. The only reflection on SceneCore itself.
package dev.floatdesk.client.surface

/**
 * SceneCore 1.0.0 keeps its renderer to itself, so it is looked up in [runtimes], the runtimes of
 * the session. Throws when there is none yet, or when a newer SceneCore names things differently.
 * Every caller has to work without it.
 */
internal fun sceneCoreRenderer(runtimes: List<Any>): Any {
    val runtime = runtimes.first { it.javaClass.simpleName == "SpatialRenderingRuntime" }
    return privateField(runtime, "renderer")
}

/** The value of a field that [owner] does not offer. */
internal fun privateField(owner: Any, name: String): Any =
    owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)!!

/** The result of a public method without parameters, on a type the app cannot name. */
internal fun publicCall(owner: Any, name: String): Any =
    owner.javaClass.getMethod(name).invoke(owner)!!
