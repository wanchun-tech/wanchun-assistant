package dev.mygo

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject

class WanchunUpdate : MyGoPlugin {
    override fun call(method: String, args: JSONObject, reply: PluginReply) {
        when (method) {
            "progress" -> reply.success(
                JSONObject()
                    .put("percent", AndroidUpdate.downloadProgress(args.optBoolean("cancel")))
                    .put("source", AndroidUpdate.downloadSource())
            )
            "update" -> {
                val activity = PluginHost.activity
                if (activity == null) {
                    reply.failure(PluginFailure("NoActivity", "更新服务不可用"))
                    return
                }
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        reply.success(JSONObject(AndroidUpdate.update(activity, args.optBoolean("install"), true)))
                    } catch (error: Exception) {
                        reply.failure(PluginFailure("UpdateFailed", error.message ?: "更新操作失败"))
                    }
                }
            }
            else -> reply.failure(PluginFailure("UnknownMethod", "未知的更新操作"))
        }
    }
}
