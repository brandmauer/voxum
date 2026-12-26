package com.brandmauer.voxum

import android.content.Context
import android.util.Base64
import java.io.IOException

/** Агент tvagent.jar на ТВ: сам устанавливается и запускается. */
class TvAgent(private val context: Context, private val adb: AdbClient) {
    private val dir = "/data/local/tmp"

    fun call(command: String, argument: String = ""): String {
        var reply = send(command, argument)
        if (!reply.startsWith("OK") && !reply.startsWith("ERR")) {
            if (reply == "OLD") Thread.sleep(1000)
            start()
            reply = send(command, argument)
        }
        return when {
            reply.startsWith("OK") -> reply.removePrefix("OK").trim()
            reply.startsWith("ERR") -> throw IOException(reply.removePrefix("ERR").trim())
            else -> throw IOException("агент на ТВ не отвечает ($dir/tvagent.log)")
        }
    }

    private fun send(command: String, argument: String) = adb.shell(
        "echo 'V89 $command $argument' | toybox nc -q 25 127.0.0.1 7912", 30000
    ).trim()

    private fun start() {
        val jar = context.assets.open("tvagent.jar").use { it.readBytes() }
        adb.shell("rm -f $dir/tvagent.b64")
        Base64.encodeToString(jar, Base64.NO_WRAP).chunked(3000).forEach {
            adb.shell("echo -n '$it' >> $dir/tvagent.b64")
        }
        adb.shell("base64 -d $dir/tvagent.b64 > $dir/tvagent.jar; rm $dir/tvagent.b64")
        adb.shell(
            "cd $dir; CLASSPATH=$dir/tvagent.jar \$(command -v setsid) nohup app_process " +
                "/system/bin TvAgent >$dir/tvagent.log 2>&1 </dev/null & sleep 2", 15000
        )
    }
}
