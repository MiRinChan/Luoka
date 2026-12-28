package io.github.libreluoka.naruru.scripts

interface ScriptRpcCallback {
    fun onRpc(method: String, payloadJson: String): String
    fun isCancelled(): Boolean
}

data class ScriptResult(val ok: Boolean, val error: String = "", val stdout: String = "")

fun interface ScriptEngineRunner {
    fun runHook(dir: String, entry: String, hook: String, context: String, callback: ScriptRpcCallback): ScriptResult
}

object PocketPyBridge : ScriptEngineRunner {
    private val library by lazy { System.loadLibrary("luoka_py") }

    // JNI modified UTF-8 cannot represent ordinary four-byte UTF-8 sequences.
    private fun encode(value: String) = value.toByteArray()
    private fun decode(value: ByteArray) = value.decodeToString()

    private external fun nativeRunHook(
        dir: String, entry: String, hook: String, context: String, callback: ScriptRpcCallback,
    ): Array<String>

    override fun runHook(dir: String, entry: String, hook: String, context: String, callback: ScriptRpcCallback): ScriptResult {
        library
        val result = nativeRunHook(dir, entry, hook, context, callback)
        return ScriptResult(result[0] == "1", result[1], result[2])
    }
}
