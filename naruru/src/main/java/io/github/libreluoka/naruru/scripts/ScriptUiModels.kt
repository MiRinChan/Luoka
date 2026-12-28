package io.github.libreluoka.naruru.scripts

import androidx.compose.runtime.Immutable
import java.net.URI

@Immutable
sealed interface ScriptUiNode {
    data class Card(val children: List<ScriptUiNode>) : ScriptUiNode
    data class CardHeader(val title: String, val icon: String? = null) : ScriptUiNode
    data class Banner(val title: String, val subtitle: String = "", val icon: String? = null) : ScriptUiNode
    data class StatusBanner(val text: String, val isError: Boolean = false, val title: String = "") : ScriptUiNode
    data class CodeBlock(val text: String) : ScriptUiNode
    data class CopyButton(val id: String, val label: String, val text: String) : ScriptUiNode
    data class Image(val src: String, val caption: String, val heightDp: Int) : ScriptUiNode
    data class Section(val title: String) : ScriptUiNode
    data class Text(val text: String, val style: String = "body", val mono: Boolean = false) : ScriptUiNode
    data class Switch(val id: String, val title: String, val checked: Boolean, val subtitle: String = "",
                      val enabled: Boolean = true) : ScriptUiNode
    data class Button(val id: String, val label: String, val primary: Boolean = false,
                      val destructive: Boolean = false, val enabled: Boolean = true,
                      val icon: String? = null) : ScriptUiNode
    data class Row(val children: List<ScriptUiNode>) : ScriptUiNode
    data class ListItem(val id: String, val title: String, val subtitle: String, val trailing: String,
                        val clickable: Boolean) : ScriptUiNode
    data class Link(val label: String, val url: String) : ScriptUiNode
    data class Input(val id: String, val label: String, val value: String, val placeholder: String,
                     val submitLabel: String?) : ScriptUiNode
    data object Divider : ScriptUiNode
    data class Output(val lines: List<String>) : ScriptUiNode
}

@Immutable
data class ScriptUiSessionState(
    val scriptId: String,
    val scriptName: String,
    val loading: Boolean = true,
    val running: Boolean = false,
    val hasCustomUi: Boolean = false,
    val nodes: List<ScriptUiNode> = emptyList(),
    val error: String? = null,
    val packageDirPath: String = "",
    val inputRevisions: Map<String, Long> = emptyMap(),
)

internal data class ScriptInputEdit(val revision: Long, val text: String)

internal fun assetSampleSize(width: Int, height: Int): Int {
    var sample = 1
    while (maxOf(width, height) / sample > 1024) sample *= 2
    return sample
}

object ScriptUiNodeParser {
    private val validIcons = setOf(
        "terminal", "folder_open", "share", "copy", "play", "refresh",
        "delete", "download", "upload", "check", "info", "settings",
    )

    fun safeUrl(url: String) = url.length <= 2048 && runCatching {
        val uri = URI(url)
        uri.scheme in listOf("http", "https") && !uri.host.isNullOrEmpty()
    }.getOrDefault(false)

    private fun asset(path: String) = path.length <= 256 && ScriptPackageValidator.safePath(path)

    private fun iconName(raw: String) = raw.takeIf { it in validIcons }

    fun parseNodes(raw: Any?): List<ScriptUiNode> {
        var remaining = 200
        fun parse(items: Any?, depth: Int): List<ScriptUiNode> = buildList {
            if (items !is List<*> || depth > 6) return@buildList
            for (item in items) {
                if (remaining == 0) break
                if (item !is Map<*, *>) continue
                fun str(key: String) = (item[key] as? String).orEmpty().take(4096)
                fun flag(key: String) = item[key] == true
                val id = str("id")
                val title = str("title")
                val label = str("label")
                val subtitle = str("subtitle")
                val enabled = item["enabled"] != false
                val type = item["type"]
                if (type in listOf("Switch", "Button", "CopyButton", "ListItem", "Input") && id.length !in 1..128) continue
                if (type in listOf("CardHeader", "Banner", "Section", "Switch", "ListItem") && title.isBlank()) continue
                if (type in listOf("Button", "CopyButton", "Input", "Link") && label.isBlank()) continue
                val node = when (type) {
                    "Card" -> {
                        if (item["children"] !is List<*>) continue
                        remaining--
                        add(ScriptUiNode.Card(parse(item["children"], depth + 1)))
                        continue
                    }
                    "CardHeader" -> ScriptUiNode.CardHeader(title, iconName(str("icon")))
                    "Banner" -> ScriptUiNode.Banner(title, subtitle, str("icon").takeIf(::asset))
                    "StatusBanner" -> ScriptUiNode.StatusBanner(
                        str("text").takeIf { it.isNotEmpty() } ?: continue,
                        flag("is_error"),
                        title,
                    )
                    "CodeBlock" -> ScriptUiNode.CodeBlock(str("text").takeIf { it.isNotEmpty() } ?: continue)
                    "CopyButton" -> {
                        val text = item["text"] as? String ?: continue
                        if (text.length !in 1..4096) continue
                        ScriptUiNode.CopyButton(id, label, text)
                    }
                    "Image" -> ScriptUiNode.Image(str("src").takeIf(::asset) ?: continue, str("caption"),
                        ((item["height_dp"] as? Number)?.toDouble()?.toInt() ?: 160).coerceIn(32, 480))
                    "Section" -> ScriptUiNode.Section(title)
                    "Text" -> ScriptUiNode.Text(str("text").takeIf { it.isNotEmpty() } ?: continue, str("style").ifEmpty { "body" }, flag("mono"))
                    "Switch" -> ScriptUiNode.Switch(id, title, flag("checked"), subtitle, enabled)
                    "Button" -> ScriptUiNode.Button(id, label, flag("primary"), flag("destructive"), enabled, iconName(str("icon")))
                    "Row" -> {
                        if (item["children"] !is List<*>) continue
                        remaining--
                        add(ScriptUiNode.Row(parse(item["children"], depth + 1)))
                        continue
                    }
                    "ListItem" -> ScriptUiNode.ListItem(id, title, subtitle, str("trailing"), flag("clickable"))
                    "Link" -> ScriptUiNode.Link(label, str("url").takeIf(::safeUrl) ?: continue)
                    "Input" -> ScriptUiNode.Input(id, label, str("value"), str("placeholder"),
                        str("submit_label").takeIf { it.isNotBlank() })
                    "Divider" -> ScriptUiNode.Divider
                    "Output" -> ScriptUiNode.Output(when (val lines = item["lines"]) {
                        is String -> listOf(lines.take(16384))
                        is List<*> -> lines.take(128).filterIsInstance<String>().map { it.take(1024) }
                        else -> continue
                    })
                    else -> continue
                }
                remaining--
                add(node)
            }
        }
        return parse(raw, 1)
    }
}
