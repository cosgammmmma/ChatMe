package app.chatme

import app.chatme.capability.CapabilityHost
import app.chatme.features.localtools.localToolsPlugin
import app.chatme.net.WebSearchRunner
import app.chatme.features.web.webPlugin
import app.chatme.features.skills.skillsPlugin
import app.chatme.net.createPublicHttpsClient
import app.chatme.net.fetchPublicWebpage

private val fetchClient by lazy { createPublicHttpsClient() }

internal fun builtInPlugins(webSearchRunner: WebSearchRunner?) = listOf(
        localToolsPlugin(),
        webPlugin({ url -> fetchPublicWebpage(fetchClient, url) }, webSearchRunner),
        skillsPlugin(),
)

internal fun builtInCapabilities(
    skills: () -> List<app.chatme.core.CapabilityDescriptor>,
    webSearchRunner: WebSearchRunner,
) = CapabilityHost(builtInPlugins(webSearchRunner), skillDescriptors = skills)
