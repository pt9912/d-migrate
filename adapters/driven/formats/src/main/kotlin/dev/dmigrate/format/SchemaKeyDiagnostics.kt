package dev.dmigrate.format

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode

/** Tracks field lookups along the parser's active branches without duplicating its field lists. */
internal object SchemaKeyDiagnostics {
    fun parse(root: JsonNode): SchemaFileRead {
        val objects = mutableListOf<TrackedObject>()
        val schema = SchemaNodeParser.parse(track(root, "", objects))
        return SchemaFileRead(schema, objects.flatMap { it.unknownKeyPaths() }.sorted())
    }

    private fun track(node: JsonNode, path: String, objects: MutableList<TrackedObject>): JsonNode = when {
        node.isObject -> TrackedObject(path).also { tracked ->
            objects += tracked
            for ((key, value) in node.properties()) {
                tracked.set<JsonNode>(key, track(value, fieldPath(path, key), objects))
            }
        }
        node.isArray -> JsonNodeFactory.instance.arrayNode(node.size()).also { tracked ->
            node.forEachIndexed { index, value -> tracked.add(track(value, "$path[$index]", objects)) }
        }
        else -> node
    }

    private fun fieldPath(parent: String, key: String): String =
        if (SIMPLE_KEY.matches(key)) {
            if (parent.isEmpty()) key else "$parent.$key"
        } else {
            "$parent[${JsonNodeFactory.instance.textNode(key)}]"
        }

    private val SIMPLE_KEY = Regex("[A-Za-z_][A-Za-z0-9_]*")

    private class TrackedObject(private val path: String) : ObjectNode(JsonNodeFactory.instance) {
        private val accessedKeys = mutableSetOf<String>()

        override fun get(propertyName: String): JsonNode? {
            accessedKeys += propertyName
            return super.get(propertyName)
        }

        // Named maps are enumerated, while records look up individual fields.
        // The descendants of an ignored key likewise receive no field lookups.
        fun unknownKeyPaths(): List<String> =
            if (accessedKeys.isEmpty()) emptyList()
            else fieldNames().asSequence().filterNot(accessedKeys::contains).map { fieldPath(path, it) }.toList()
    }
}
