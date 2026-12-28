package app.shair

import android.app.*
import android.content.Intent
import android.os.Environment
import org.apache.ftpserver.DataConnectionConfigurationFactory
import org.apache.ftpserver.FtpServer
import org.apache.ftpserver.FtpServerFactory
import org.apache.ftpserver.ftplet.*
import org.apache.ftpserver.listener.ListenerFactory
import org.apache.ftpserver.usermanager.PropertiesUserManagerFactory
import org.apache.ftpserver.usermanager.impl.BaseUser
import org.apache.ftpserver.usermanager.impl.WritePermission

class ServerService : Service() {
    companion object {
        @Volatile var password: String? = null  // non-null while running
    }
    private var server: FtpServer? = null
    override fun onBind(i: Intent?) = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (server != null) return START_NOT_STICKY
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("ftp", "FTP server", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, Notification.Builder(this, "ftp")
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Shair is sharing").build())
        try {
            val pass = i?.getStringExtra("pass") ?: return stop()
            val listener = ListenerFactory().apply {
                port = 2121
                dataConnectionConfiguration = DataConnectionConfigurationFactory()
                    .apply { passivePorts = "50000-50020" }.createDataConnectionConfiguration()
            }
            val users = PropertiesUserManagerFactory().createUserManager()
            users.save(BaseUser().apply {
                name = "phone"; password = pass
                homeDirectory = Environment.getExternalStorageDirectory().path
                authorities = listOf(WritePermission())
            })
            server = FtpServerFactory().apply {
                ftplets = mutableMapOf<String, Ftplet>("log" to LogFtplet())
                addListener("default", listener.createListener()); userManager = users
            }.createServer().also { it.start() }
            password = pass
            EventLog.add("Sharing on, port 2121")
        } catch (e: Exception) {
            EventLog.add("Server failed: ${e.message}")
            return stop()
        }
        return START_NOT_STICKY
    }
    private fun stop(): Int { stopSelf(); return START_NOT_STICKY }
    override fun onDestroy() { server?.stop(); server = null; password = null; EventLog.add("Sharing off") }
}

/** In-memory status log shown at the bottom of the screen. */
object EventLog {
    val lines = ArrayDeque<String>()
    var listener: (() -> Unit)? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    fun add(message: String) {
        val time = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        main.post {
            lines.addLast("$time  $message")
            if (lines.size > 200) lines.removeFirst()
            listener?.invoke()
        }
    }
}

/** Records what connected devices do. Passwords are never logged. */
class LogFtplet : DefaultFtplet() {
    private fun who(s: FtpSession) = s.clientAddress?.address?.hostAddress ?: "Client"

    override fun onConnect(session: FtpSession): FtpletResult {
        EventLog.add("${who(session)} connected")
        return super.onConnect(session)
    }

    override fun onDisconnect(session: FtpSession): FtpletResult {
        EventLog.add("${who(session)} disconnected")
        return super.onDisconnect(session)
    }

    override fun afterCommand(session: FtpSession, request: FtpRequest, reply: FtpReply?): FtpletResult {
        val action = mapOf("PASS" to "login", "RETR" to "download", "STOR" to "upload", "APPE" to "upload",
            "DELE" to "delete", "RMD" to "delete folder", "MKD" to "new folder",
            "RNFR" to "rename from", "RNTO" to "rename to")[request.command.uppercase()]
        if (action != null) {
            val target = if (action == "login") "" else " ${request.argument}"
            val failed = if ((reply?.code ?: 0) >= 400) " (failed)" else ""
            EventLog.add("${who(session)} $action$target$failed")
        }
        return super.afterCommand(session, request, reply)
    }
}
