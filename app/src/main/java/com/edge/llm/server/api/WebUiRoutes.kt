package com.edge.llm.server.api

import android.content.Context
import com.edge.llm.server.edge.WebUiManager
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import java.io.File

/**
 * Serves the decoupled Web UI from `filesDir/webui/` when installed,
 * or the minimal embedded bootstrap page (`assets/webui/index.html`) when not yet downloaded.
 */
fun Route.installWebUiRoutes(context: Context) {
    get("/ui") { serveWebUiFile(call, context, "index.html") }
    get("/ui/") { serveWebUiFile(call, context, "index.html") }
    get("/ui/{path...}") {
        val parts = call.parameters.getAll("path").orEmpty()
        val rel = if (parts.isEmpty()) "index.html" else parts.joinToString("/")
        serveWebUiFile(call, context, rel)
    }
}

private suspend fun serveWebUiFile(call: ApplicationCall, context: Context, relativePath: String) {
    val cleanRel = relativePath.trimStart('/').ifEmpty { "index.html" }

    if (WebUiManager.isInstalled(context)) {
        val rootDir = WebUiManager.getWebUiDir(context)
        val rootCanonical = rootDir.canonicalPath
        val target = File(rootDir, cleanRel)
        val targetCanonical = target.canonicalPath

        if (targetCanonical != rootCanonical && !targetCanonical.startsWith(rootCanonical + File.separator)) {
            call.respondText("Forbidden", ContentType.Text.Plain, HttpStatusCode.Forbidden)
            return
        }
        val fileToServe = if (target.isDirectory) File(target, "index.html") else target
        if (!fileToServe.isFile) {
            call.respondText("Not found: $cleanRel", ContentType.Text.Plain, HttpStatusCode.NotFound)
            return
        }

        call.response.header(HttpHeaders.CacheControl, "no-cache")
        call.respondBytes(fileToServe.readBytes(), contentTypeFor(fileToServe.name))
        return
    }

    // Bootstrap mode: only index.html is embedded in the APK
    if (cleanRel != "index.html") {
        call.respondText("Web UI not installed yet. Open /ui to download webui.zip.", ContentType.Text.Plain, HttpStatusCode.NotFound)
        return
    }

    val html = try {
        context.assets.open("webui/index.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
    } catch (e: Exception) {
        call.respondText("Bootstrap asset missing: ${e.message}", ContentType.Text.Plain, HttpStatusCode.InternalServerError)
        return
    }
    call.response.header(HttpHeaders.CacheControl, "no-cache")
    call.respondText(html, ContentType.Text.Html.withCharset(Charsets.UTF_8))
}

private fun contentTypeFor(filename: String): ContentType = when (filename.substringAfterLast('.', "").lowercase()) {
    "html", "htm" -> ContentType.Text.Html.withCharset(Charsets.UTF_8)
    "js", "mjs" -> ContentType.Application.JavaScript.withCharset(Charsets.UTF_8)
    "css" -> ContentType.Text.CSS.withCharset(Charsets.UTF_8)
    "json" -> ContentType.Application.Json.withCharset(Charsets.UTF_8)
    "svg" -> ContentType.Image.SVG
    "png" -> ContentType.Image.PNG
    "jpg", "jpeg" -> ContentType.Image.JPEG
    else -> ContentType.Text.Plain.withCharset(Charsets.UTF_8)
}
