package moe.matsuri.nb4a.utils

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.ktx.LogRedactor
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.utils.CrashHandler
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets

object SendLog {
    private const val STALE_LOG_MS = 24L * 60 * 60 * 1000
    private const val MAX_NEKO_LOG_EXPORT_BYTES = 4L * 1024 * 1024

    // Create full log and send
    fun sendLog(context: Context, title: String) {
        val logDir = File(app.cacheDir, "log").also { it.mkdirs() }
        val now = System.currentTimeMillis()
        logDir.listFiles()?.forEach { old ->
            if (old.isFile && now - old.lastModified() > STALE_LOG_MS) {
                runCatching { old.delete() }
            }
        }
        val logFile = File.createTempFile("$title ", ".log", logDir)

        BufferedWriter(OutputStreamWriter(FileOutputStream(logFile), StandardCharsets.UTF_8)).use { writer ->
            writer.write(LogRedactor.redact(CrashHandler.buildReportHeader()))
            writer.write("Logcat: \n\n")

            try {
                val proc = Runtime.getRuntime().exec(arrayOf("logcat", "-d"))
                proc.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        writer.write(LogRedactor.redact(line))
                        writer.newLine()
                    }
                }
                proc.destroy()
            } catch (e: IOException) {
                Logs.w(e)
                writer.write("Export logcat error: ")
                writer.write(LogRedactor.redact(CrashHandler.formatThrowable(e)))
            }

            writer.write("\n\n")
            val nekoBytes = getNekoLog(MAX_NEKO_LOG_EXPORT_BYTES)
            nekoBytes.inputStream().bufferedReader().useLines { lines ->
                var inPrivateKey = false
                lines.forEach { line ->
                    if (line.contains("-----BEGIN ") && line.contains("PRIVATE KEY-----")) {
                        inPrivateKey = true
                        writer.write("[private key redacted]")
                        writer.newLine()
                        return@forEach
                    }
                    if (inPrivateKey) {
                        if (line.contains("-----END ") && line.contains("PRIVATE KEY-----")) {
                            inPrivateKey = false
                        }
                        return@forEach
                    }
                    writer.write(LogRedactor.redact(line))
                    writer.newLine()
                }
            }
        }

        context.startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType("text/x-log")
                    .setFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .putExtra(
                        Intent.EXTRA_STREAM, FileProvider.getUriForFile(
                            context, BuildConfig.APPLICATION_ID + ".cache", logFile
                        )
                    ), context.getString(androidx.appcompat.R.string.abc_shareactionprovider_share_with)
            )
        )
    }

    // Get log bytes from neko.log
    fun getNekoLog(max: Long): ByteArray {
        return try {
            val file = File(
                SagerNet.application.cacheDir,
                "neko.log"
            )
            val len = file.length()
            val stream = FileInputStream(file)
            if (max in 1 until len) {
                stream.skip(len - max)
            }
            stream.use { it.readBytes() }
        } catch (e: Exception) {
            e.stackTraceToString().toByteArray()
        }
    }
}
