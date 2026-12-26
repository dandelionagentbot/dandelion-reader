package mihon.core.common.extensions

import kotlinx.serialization.json.JsonObject

val JsonObject.Companion.EMPTY: JsonObject by lazy { JsonObject(emptyMap()) }
