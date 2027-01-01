package dev.floatdesk.client.surface

import dev.floatdesk.client.geometry.MonitorMesh
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A glTF binary file with one mesh that shows [png].
 *
 * Without a [mesh] it is a flat unit square, or one triangle with [interactionTriangle]. The
 * positions of a mesh are divided by its size, so that the entity can be scaled to the desktop.
 * With [interactionOnly] it is invisible and only receives input.
 */
internal fun frozenFrameGlb(
    png: ByteArray,
    mesh: MonitorMesh? = null,
    interactionOnly: Boolean = false,
    transparent: Boolean = false,
    interactionTriangle: Boolean = false,
): ByteArray {
    val positions =
        mesh
            ?.positions
            ?.mapIndexed { index, v -> v / (if (index % 3 == 1) mesh.height else mesh.width) }
            ?.toFloatArray()
            ?: if (interactionTriangle) floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f)
            else floatArrayOf(-.5f, -.5f, 0f, .5f, -.5f, 0f, .5f, .5f, 0f, -.5f, .5f, 0f)
    val uv =
        mesh?.texCoords
            ?: if (interactionTriangle) floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f)
            else floatArrayOf(0f, 1f, 1f, 1f, 1f, 0f, 0f, 0f)
    val indices =
        mesh?.indices
            ?: if (interactionTriangle) intArrayOf(0, 1, 2) else intArrayOf(0, 1, 2, 0, 2, 3)
    val count = positions.size / 3
    require(count <= 65535)
    val positionBytes = positions.size * 4
    val uvOffset = positionBytes * 2
    val indexOffset = uvOffset + uv.size * 4
    val pngOffset = (indexOffset + indices.size * 2 + 3) / 4 * 4
    val rawLength = pngOffset + png.size
    val binary = ByteBuffer.allocate((rawLength + 3) / 4 * 4).order(ByteOrder.LITTLE_ENDIAN)
    for (v in positions) binary.putFloat(v)
    repeat(count) {
        binary.putFloat(0f)
        binary.putFloat(0f)
        binary.putFloat(1f)
    }
    for (v in uv) binary.putFloat(v)
    for (v in indices) binary.putShort(v.toShort())
    while (binary.position() < pngOffset) binary.put(0.toByte())
    binary.put(png)
    val minimum =
        (0..2).map { axis -> positions.indices.filter { it % 3 == axis }.minOf { positions[it] } }
    val maximum =
        (0..2).map { axis -> positions.indices.filter { it % 3 == axis }.maxOf { positions[it] } }
    val color = if (interactionOnly) ",\"baseColorFactor\":[1,1,1,0]" else ""
    val alpha = if (interactionOnly) "BLEND" else if (transparent) "MASK" else "OPAQUE"
    val json =
        """{"asset":{"version":"2.0"},"extensionsUsed":["KHR_materials_unlit"],
      "scene":0,"scenes":[{"nodes":[0]}],"nodes":[{"mesh":0}],
      "meshes":[{"primitives":[{"attributes":{"POSITION":0,"NORMAL":1,"TEXCOORD_0":2},"indices":3,"material":0}]}],
      "materials":[{"extensions":{"KHR_materials_unlit":{}},"pbrMetallicRoughness":{"baseColorTexture":{"index":0}$color,"metallicFactor":0,"roughnessFactor":1},"alphaMode":"$alpha","doubleSided":true}],
      "textures":[{"source":0,"sampler":0}],"images":[{"bufferView":4,"mimeType":"image/png"}],
      "samplers":[{"magFilter":9729,"minFilter":9729,"wrapS":33071,"wrapT":33071}],
      "buffers":[{"byteLength":$rawLength}],
      "bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":$positionBytes,"target":34962},{"buffer":0,"byteOffset":$positionBytes,"byteLength":$positionBytes,"target":34962},{"buffer":0,"byteOffset":$uvOffset,"byteLength":${uv.size * 4},"target":34962},{"buffer":0,"byteOffset":$indexOffset,"byteLength":${indices.size * 2},"target":34963},{"buffer":0,"byteOffset":$pngOffset,"byteLength":${png.size}}],
      "accessors":[{"bufferView":0,"componentType":5126,"count":$count,"type":"VEC3","min":$minimum,"max":$maximum},{"bufferView":1,"componentType":5126,"count":$count,"type":"VEC3"},{"bufferView":2,"componentType":5126,"count":$count,"type":"VEC2"},{"bufferView":3,"componentType":5123,"count":${indices.size},"type":"SCALAR"}]}"""
            .toByteArray()
    val jsonLength = (json.size + 3) / 4 * 4
    return ByteBuffer.allocate(28 + jsonLength + binary.capacity())
        .order(ByteOrder.LITTLE_ENDIAN)
        .apply {
            putInt(0x46546c67)
            putInt(2)
            putInt(capacity())
            putInt(jsonLength)
            putInt(0x4e4f534a)
            put(json)
            repeat(jsonLength - json.size) { put(32.toByte()) }
            putInt(binary.capacity())
            putInt(0x004e4942)
            put(binary.array())
        }
        .array()
}

/** One triangle mesh/material shared by all independently transformed collider nodes. */
internal fun interactionGridGlb(png: ByteArray, columns: Int = 12, rows: Int = 8): ByteArray {
    val original = frozenFrameGlb(png, interactionOnly = true, interactionTriangle = true)
    val header = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
    val oldLength = header.getInt(12)
    val oldJson = String(original, 20, oldLength, Charsets.UTF_8)
    val count = columns * rows * 2
    val json =
        oldJson
            .replace(
                "\"nodes\":[0]",
                "\"nodes\":[" + (0 until count).joinToString(",") { (it * 2).toString() } + "]",
            )
            .replace(
                "\"nodes\":[{\"mesh\":0}]",
                "\"nodes\":[" +
                    (0 until count).joinToString(",") {
                        "{\"children\":[${it*2+1}],\"name\":\"patch-$it\"},{\"mesh\":0}"
                    } +
                    "]",
            )
            .trimEnd()
            .toByteArray()
    val length = (json.size + 3) / 4 * 4
    val binary = original.copyOfRange(20 + oldLength, original.size)
    return ByteBuffer.allocate(20 + length + binary.size)
        .order(ByteOrder.LITTLE_ENDIAN)
        .apply {
            putInt(0x46546c67)
            putInt(2)
            putInt(capacity())
            putInt(length)
            putInt(0x4e4f534a)
            put(json)
            repeat(length - json.size) { put(32.toByte()) }
            put(binary)
        }
        .array()
}

/** One snapshot texture/material, with independently deformable textured triangles. */
internal fun snapshotGridGlb(png: ByteArray, columns: Int = 16, rows: Int = 10): ByteArray {
    val original = frozenFrameGlb(png, interactionTriangle = true, transparent = true)
    val oldLength = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN).getInt(12)
    var json = String(original, 20, oldLength, Charsets.UTF_8).replace(Regex("\\s+"), "")
    val originalBinary = original.copyOfRange(28 + oldLength, original.size)
    val count = columns * rows * 2
    val binary =
        ByteBuffer.allocate(originalBinary.size + count * 24).order(ByteOrder.LITTLE_ENDIAN)
    binary.put(originalBinary)
    for (row in 0 until rows) for (col in 0 until columns) for (part in 0..1) {
        val corners =
            if (part == 0) listOf(col to row, col to row + 1, col + 1 to row)
            else listOf(col + 1 to row, col to row + 1, col + 1 to row + 1)
        for ((x, y) in corners) {
            binary.putFloat(x.toFloat() / columns)
            binary.putFloat(y.toFloat() / rows)
        }
    }
    json =
        json
            .replace(
                "\"nodes\":[0]",
                "\"nodes\":[" + (0 until count).joinToString(",") { (it * 2).toString() } + "]",
            )
            .replace(
                "\"nodes\":[{\"mesh\":0}]",
                "\"nodes\":[" +
                    (0 until count).joinToString(",") {
                        "{\"children\":[${it*2+1}]},{\"mesh\":$it}"
                    } +
                    "]",
            )
    val start = json.indexOf("\"meshes\":")
    val end = json.indexOf(",\"materials\":", start)
    val meshes =
        (0 until count).joinToString(",") {
            "{\"primitives\":[{\"attributes\":{\"POSITION\":0,\"NORMAL\":1,\"TEXCOORD_0\":${4+it}},\"indices\":3,\"material\":0}]}"
        }
    json = json.substring(0, start) + "\"meshes\":[" + meshes + "]" + json.substring(end)
    json =
        json.replace(
            // Android refuses a brace or bracket that is not escaped. The JVM of the checks does
            // not.
            Regex("\"buffers\":\\[\\{\"byteLength\":\\d+\\}\\]"),
            "\"buffers\":[{\"byteLength\":${binary.capacity()}}]",
        )
    json =
        json.replace(
            "],\"accessors\":[",
            ",{\"buffer\":0,\"byteOffset\":${originalBinary.size},\"byteLength\":${count*24},\"target\":34962}],\"accessors\":[",
        )
    val accessors =
        (0 until count).joinToString(",") {
            "{\"bufferView\":5,\"byteOffset\":${it*24},\"componentType\":5126,\"count\":3,\"type\":\"VEC2\"}"
        }
    json = json.dropLast(2) + "," + accessors + "]}"
    val bytes = json.toByteArray()
    val size = (bytes.size + 3) / 4 * 4
    return ByteBuffer.allocate(28 + size + binary.capacity())
        .order(ByteOrder.LITTLE_ENDIAN)
        .apply {
            putInt(0x46546c67)
            putInt(2)
            putInt(capacity())
            putInt(size)
            putInt(0x4e4f534a)
            put(bytes)
            repeat(size - bytes.size) { put(32.toByte()) }
            putInt(binary.capacity())
            putInt(0x004e4942)
            put(binary.array())
        }
        .array()
}
