package app.chatme

import app.chatme.capability.CapabilityHost
import app.chatme.core.CapabilityDescriptor
import app.chatme.net.WebSearchRunner

internal fun testCapabilities(
    skills: () -> List<CapabilityDescriptor> = { emptyList() },
    webSearchRunner: WebSearchRunner? = null,
) = CapabilityHost(builtInPlugins(webSearchRunner), skillDescriptors = skills)

internal val testPlugins = listOf<app.chatme.capability.CapabilityPlugin>(
    app.chatme.features.probe.probePlugin(),
)
