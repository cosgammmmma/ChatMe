package app.chatme

import app.chatme.capability.CapabilityHost
import app.chatme.capability.CapabilityPlugin
import app.chatme.features.localtools.localToolsPlugin
import app.chatme.net.WebSearchRunner
import app.chatme.net.createWebSearchTool
import app.chatme.net.webFetchTool

internal fun builtInCapabilities(webSearchRunner: WebSearchRunner? = null) = CapabilityHost(
    listOf(
        localToolsPlugin(),
        CapabilityPlugin("web", buildList {
            add(webFetchTool)
            if (webSearchRunner != null) add(createWebSearchTool(webSearchRunner))
        }),
    ),
)
