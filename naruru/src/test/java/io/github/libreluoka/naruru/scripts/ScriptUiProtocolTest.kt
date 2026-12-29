package io.github.libreluoka.naruru.scripts

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ScriptUiProtocolTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun nodesAndLimits() {
        val names = "Card CardHeader Banner StatusBanner CodeBlock CopyButton Image Section Text Switch Button Row ListItem Link Input Divider Output".split(" ")
        val nodes = ScriptUiNodeParser.parseNodes(names.map {
            mapOf("type" to it, "id" to "x", "title" to "t", "text" to "a".repeat(if (it == "CopyButton") 4096 else 5000), "label" to "ok",
                "src" to "icons/test.png", "url" to "https://example.com", "children" to emptyList<Any>(),
                "lines" to listOf("one"), "icon" to "terminal")
        })
        for (text in listOf("", "a".repeat(4097))) {
            val copy = mapOf("type" to "CopyButton", "id" to "x", "label" to "Copy", "text" to text)
            assertTrue(ScriptUiNodeParser.parseNodes(listOf(copy)).isEmpty())
        }
        assertEquals(names, nodes.map { it.javaClass.simpleName })
        assertEquals(4096, (nodes[8] as ScriptUiNode.Text).text.length)
        assertEquals("terminal", (nodes[1] as ScriptUiNode.CardHeader).icon)
        assertEquals("terminal", (nodes[10] as ScriptUiNode.Button).icon)
        val invalid = listOf("../x", "/x", "a\\b").map { mapOf("type" to "Image", "src" to it) } +
            listOf("javascript:test", "file:///x", "http://").map {
                mapOf("type" to "Link", "label" to "x", "url" to it)
            }
        assertTrue(ScriptUiNodeParser.parseNodes(invalid + listOf(null, 1, mapOf("type" to "Button"))).isEmpty())
        fun row(children: Any) = mapOf("type" to "Row", "children" to children)
        val many = ScriptUiNodeParser.parseNodes(listOf(row(List(250) { mapOf("type" to "Divider") })))
        assertEquals(199, (many.single() as ScriptUiNode.Row).children.size)
        var nested: Any = emptyList<Any>()
        repeat(10) { nested = listOf(row(nested)) }
        var parsed = ScriptUiNodeParser.parseNodes(nested)
        repeat(6) { parsed = (parsed.single() as ScriptUiNode.Row).children }
        assertTrue(parsed.isEmpty())
    }

    @Test fun sessionLifecycle() {
        val id = "dev.example"
        val repo = ScriptRepository(temp.root)
        val bytes = """{"manifest_version":1,"id":"$id","name":"Example","triggers":[]}""".toByteArray()
        repo.install(ParsedScriptPackage(ScriptPackageValidator.manifest(bytes),
            mapOf("manifest.json" to bytes, "main.py" to byteArrayOf()), bytes.size))
        repo.setEnabled(id, true)
        val states = LinkedBlockingQueue<ScriptUiSessionState>()
        val received = LinkedBlockingQueue<Map<*, *>>()
        val logs = ScriptLogStore(temp.root)
        var count = 0
        val engine = ScriptEngineRunner { _, _, _, _, callback ->
            if (++count == 3) error("broken")
            if (count == 1) {
                callback.onRpc("ui.render", """{"nodes":[{"type":"Divider"}]}""")
                repeat(4) {
                    val json = callback.onRpc("ui.wait_event", if (it == 0) """{"timeout":0.05}""" else "{}")
                    received.add((ScriptJson.parse(json) as Map<*, *>)["result"] as Map<*, *>)
                }
                for (method in listOf("clipboard.set", "files.export_dir", "files.share_zip")) {
                    received.add(ScriptJson.parse(callback.onRpc(method, "{}")) as Map<*, *>)
                }
            }
            ScriptResult(true)
        }
        ScriptRuntimeManager(repo, logs, ScriptKvStore(temp.root), engine, { _, _ -> "" }, { _, _, _ -> }).use { runtime ->
            fun open(): ScriptUiSessionState {
                runtime.openUiSession(id) { states.add(it) }
                return checkNotNull(states.poll(3, TimeUnit.SECONDS))
            }
            fun next() = checkNotNull(received.poll(3, TimeUnit.SECONDS))
            assertTrue(open().let { it.running && it.hasCustomUi && it.nodes.single() == ScriptUiNode.Divider })
            assertEquals("timeout", next()["type"])
            runtime.sendUiEvent(id, "change", "s", true)
            runtime.sendUiEvent(id, "click", "b")
            assertEquals(mapOf("type" to "change", "id" to "s", "value" to true), next())
            assertEquals("click", next()["type"])
            runtime.closeUiSession()
            assertEquals("close", next()["type"])
            repeat(3) { assertEquals("This action requires an active script UI", next()["error"]) }
            assertTrue(open().let { !it.loading && !it.running && !it.hasCustomUi && it.error == null })
            assertEquals("broken", open().error)
            assertEquals("broken", logs.entries().last().message)
        }
    }

    @Test fun assetNamesAndBitmapSampling() {
        val path = "assets/chart..png"
        val image = ScriptUiNodeParser.parseNodes(listOf(mapOf("type" to "Image", "src" to path))).single()
        assertEquals(path, (image as ScriptUiNode.Image).src)
        val parsedFloat = ScriptJson.parse("""[{"type":"Image","src":"assets/chart.png","height_dp":240.0}]""") as List<*>
        val floatImage = ScriptUiNodeParser.parseNodes(parsedFloat).single() as ScriptUiNode.Image
        assertEquals(240, floatImage.heightDp)
        assertEquals(1, assetSampleSize(1, 1024))
        assertEquals(2, assetSampleSize(1025, 1))
        assertEquals(32, assetSampleSize(32, 32768))
    }

    @Test fun floatingPointJson() {
        assertEquals("[0.5,-1.25]", ScriptJson.stringify(listOf(0.5, -1.25f)))
        for (bad in listOf(Double.NaN, Float.NaN, Double.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { ScriptJson.stringify(bad) }
        }
    }

    @Test fun hostBridgeRpcsAndCustomTitle() {
        val id = "io.github.libreluoka.rish"
        val repo = ScriptRepository(temp.root)
        val manifest = """{"manifest_version":1,"id":"$id","name":"rish","triggers":[]}""".toByteArray()
        repo.install(ParsedScriptPackage(
            ScriptPackageValidator.manifest(manifest),
            mapOf(
                "manifest.json" to manifest,
                "main.py" to byteArrayOf(),
                "assets/rish_shizuku.dex" to "DEX".toByteArray(),
            ),
            manifest.size + 3,
        ))
        repo.setEnabled(id, true)
        val copied = mutableListOf<String>()
        val exportedNames = mutableListOf<String>()
        val sharedArchives = mutableListOf<String>()
        val host = object : ScriptHostServices {
            override fun locale() = "zh-CN"
            override fun copyToClipboard(text: String) { copied += text }
            override fun exportToDirectory(
                packageDir: java.io.File,
                files: List<ScriptExportFile>,
                cancelled: () -> Boolean,
            ): List<String> {
                exportedNames += files.map { it.name }
                return files.map { it.name }
            }
            override fun shareZip(
                scriptId: String,
                packageDir: java.io.File,
                archiveName: String,
                files: List<ScriptExportFile>,
                title: String,
                cancelled: () -> Boolean,
            ) {
                sharedArchives += "$scriptId:$archiveName:${files.size}:$title"
            }
        }
        val states = LinkedBlockingQueue<ScriptUiSessionState>()
        val rejected = LinkedBlockingQueue<String>()
        val engine = ScriptEngineRunner { _, _, hook, _, callback ->
            if (hook != "on_user_open") {
                for (method in listOf("clipboard.set", "files.export_dir", "files.share_zip")) {
                    val reply = ScriptJson.parse(callback.onRpc(method, "{}")) as Map<*, *>
                    rejected.add(reply["error"].toString())
                }
                return@ScriptEngineRunner ScriptResult(true)
            }
            val locale = (ScriptJson.parse(callback.onRpc("host.locale", "{}")) as Map<*, *>)["result"]
            assertEquals("zh-CN", locale)
            callback.onRpc("clipboard.set", """{"text":"RISH_APPLICATION_ID=com.termux sh rish"}""")
            val exportRes = ScriptJson.parse(callback.onRpc(
                "files.export_dir",
                """{"files":[{"name":"rish","text":"#!/system/bin/sh\n"},{"name":"rish_shizuku.dex","asset":"assets/rish_shizuku.dex"}]}""",
            )) as Map<*, *>
            assertEquals(true, exportRes["ok"])
            val shareRes = ScriptJson.parse(callback.onRpc(
                "files.share_zip",
                """{"archive_name":"libreluoka-rish.zip","title":"导出 Luoka rish","files":[{"name":"rish","text":"#!/system/bin/sh\n"}]}""",
            )) as Map<*, *>
            assertEquals(true, shareRes["ok"])
            callback.onRpc("ui.render", """{"title":"在终端应用中使用","nodes":[{"type":"Divider"}]}""")
            ScriptResult(true)
        }
        ScriptRuntimeManager(repo, ScriptLogStore(temp.root), ScriptKvStore(temp.root), engine,
            { _, _ -> "" }, { _, _, _ -> }, host = host).use { runtime ->
            runtime.runManual(id)
            repeat(3) {
                assertEquals("This action requires an active script UI", rejected.poll(3, TimeUnit.SECONDS))
            }
            runtime.openUiSession(id) { states.add(it) }
            val rendered = checkNotNull(states.poll(3, TimeUnit.SECONDS))
            assertEquals("在终端应用中使用", rendered.scriptName)
            assertEquals(listOf("RISH_APPLICATION_ID=com.termux sh rish"), copied)
            assertEquals(listOf("rish", "rish_shizuku.dex"), exportedNames)
            assertEquals(listOf("$id:libreluoka-rish.zip:1:导出 Luoka rish"), sharedArchives)
        }
    }
}
