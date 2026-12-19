package app.chatme.core

/** Single model selection target used by default conversations. */
data class ModelTarget(
    val providerId: String? = null,
    val modelId: String? = null,
    val effort: String = "default",
)

/** Outcome of resolving a [ModelTarget] through an optional [ModelResolver]. */
data class ModelResolution(
    val target: ModelTarget,
    val label: String? = null,
    val issue: String = "",
)

/** Optional seam allowing routing extensions to map a selection without coupling core chat logic to route tables. */
fun interface ModelResolver {
    fun resolve(target: ModelTarget): ModelResolution
}

/** Default resolver that keeps the conversation's direct [ModelTarget] unchanged. */
object DefaultModelResolver : ModelResolver {
    override fun resolve(target: ModelTarget): ModelResolution = ModelResolution(target)
}
