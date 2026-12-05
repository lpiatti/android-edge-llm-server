package com.edge.llm.server.api

import android.content.Context
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import java.io.File

/**
 * Serves the embedded HTML/JS/CSS control panel at /ui.
 * Supports an external override at getExternalFilesDir(null)/webui/index.html if present,
 * otherwise falls back cleanly to assets/webui/index.html bundled inside the APK.
 */
fun Route.installWebUiRoutes(context: Context) {
    get("/ui") { serveIndexHtml(call, context) }
    get("/ui/") { serveIndexHtml(call, context) }
    get("/ui/index.html") { serveIndexHtml(call, context) }
}

private suspend fun serveIndexHtml(call: ApplicationCall, context: Context) {
    val externalOverride = context.getExternalFilesDir(null)?.let { File(it, "webui/index.html") }
    val html = try {
        if (externalOverride != null && externalOverride.exists() && externalOverride.isFile) {
            externalOverride.readText(Charsets.UTF_8)
        } else {
            context.assets.open("webui/index.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
    } catch (e: Exception) {
        call.respondText(
            "Web UI asset missing: ${e.message}",
            ContentType.Text.Plain,
            HttpStatusCode.InternalServerError
        )
        return
    }
    call.respondText(html, ContentType.Text.Html.withCharset(Charsets.UTF_8))
}
