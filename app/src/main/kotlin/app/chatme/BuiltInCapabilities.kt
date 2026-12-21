package app.chatme

import app.chatme.capability.CapabilityHost
import app.chatme.capability.CapabilityPlugin
import app.chatme.features.localtools.localToolsPlugin
import app.chatme.net.WebSearchRunner
import app.chatme.net.calculator
import app.chatme.net.checklistTool
import app.chatme.net.createWebSearchTool
import app.chatme.net.dateTimeTool
import app.chatme.net.webFetchTool

internal fun builtInCapabilities(webSearchRunner: WebSearchRunner? = null) = CapabilityHost(
    listOf(
        // Keep the existing settings and protocol order while only units has migrated.
        CapabilityPlugin("legacycalculator", listOf(calculator)),
        localToolsPlugin(),
        CapabilityPlugin("legacytail", buildList {
            add(dateTimeTool)
            add(checklistTool)
            add(webFetchTool)
            if (webSearchRunner != null) add(createWebSearchTool(webSearchRunner))
        }),
    ),
)
