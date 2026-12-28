package app.shair

import android.app.*
import android.content.Intent
import android.os.Environment
import org.apache.ftpserver.DataConnectionConfigurationFactory
import org.apache.ftpserver.FtpServer
import org.apache.ftpserver.FtpServerFactory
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
                addListener("default", listener.createListener()); userManager = users
            }.createServer().also { it.start() }
            password = pass
        } catch (e: Exception) {
            android.widget.Toast.makeText(this, "Server failed: ${e.message}", 1).show()
            return stop()
        }
        return START_NOT_STICKY
    }
    private fun stop(): Int { stopSelf(); return START_NOT_STICKY }
    override fun onDestroy() { server?.stop(); server = null; password = null }
}
