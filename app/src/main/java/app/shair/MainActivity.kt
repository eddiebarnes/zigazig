package app.shair

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.webkit.MimeTypeMap
import android.widget.*
import androidx.core.content.FileProvider
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPFile
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val root: File = Environment.getExternalStorageDirectory()
    private var dir = root
    private var tab = 0
    private var clip: File? = null
    private var moving = false
    private val ftp = FTPClient()
    private val io = Executors.newSingleThreadExecutor()  // all FTP and file work
    private var remoteDir = "/"
    private var remote = listOf<FTPFile>()
    private var connected = false
    private lateinit var title: TextView
    private lateinit var actions: LinearLayout
    private lateinit var list: ListView
    private lateinit var tabs: LinearLayout

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val page = column().apply { fitsSystemWindows = true }
        tabs = LinearLayout(this)
        listOf("Files", "Remote", "Host").forEachIndexed { n, name ->
            tabs.addView(button(name) { tab = n; render() }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        title = TextView(this).apply { textSize = 16f; setPadding(32, 24, 32, 24); setTextIsSelectable(true) }
        actions = LinearLayout(this)
        list = ListView(this)
        listOf(tabs, title, actions).forEach { page.addView(it) }
        page.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(page)
        askAccess()
    }

    private fun askAccess() {
        val wanted = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT < 30) wanted += Manifest.permission.WRITE_EXTERNAL_STORAGE
        if (wanted.isNotEmpty()) requestPermissions(wanted.toTypedArray(), 1)
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager())
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName")))
    }

    private fun hasAccess() = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    override fun onResume() { super.onResume(); render() }
    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) = render()

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun button(text: String, click: () -> Unit) =
        Button(this).apply { this.text = text; isAllCaps = false; setOnClickListener { click() } }
    private fun action(text: String, click: () -> Unit) =
        actions.addView(button(text, click), LinearLayout.LayoutParams(0, -2, 1f))
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun rows(names: List<String>, open: (Int) -> Unit, hold: ((Int) -> Unit)? = null) {
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, names)
        list.setOnItemClickListener { _, _, n, _ -> open(n) }
        list.setOnItemLongClickListener { _, _, n, _ -> hold?.invoke(n); true }
    }

    private fun render() {
        for (n in 0 until tabs.childCount) tabs.getChildAt(n).isSelected = n == tab
        actions.removeAllViews()
        rows(emptyList(), {})
        when (tab) { 0 -> local(); 1 -> remoteTab(); else -> host() }
    }

    /** Runs slow work off the UI thread, then redraws. */
    private fun work(msg: String, job: () -> Unit) {
        toast("$msg…")
        io.execute {
            val error = try { job(); null } catch (e: Exception) { e.message ?: "Failed" }
            runOnUiThread { toast(error ?: "$msg: done"); render() }
        }
    }

    // ---------- Local browser ----------
    private fun local() {
        title.text = dir.path
        if (!hasAccess()) { action("Allow file access") { askAccess() }; return }
        val files = dir.listFiles().orEmpty().sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
        if (dir != root) action("Up") { dir = dir.parentFile!!; render() }
        action("New folder") { ask("Folder name") { check(File(dir, it).mkdir()) { "Couldn't create" } } }
        clip?.let { src -> action("Paste") { paste(src) } }
        rows(files.map { if (it.isDirectory) "📁  ${it.name}" else "📄  ${it.name}  (${size(it.length())})" },
            { val f = files[it]; if (f.isDirectory) { dir = f; render() } else open(f) },
            { menu(files[it]) })
    }

    private fun menu(f: File) {
        val items = mutableListOf("Copy", "Move", "Rename", "Delete")
        if (connected && f.isFile) items += "Send to remote"
        AlertDialog.Builder(this).setTitle(f.name).setItems(items.toTypedArray()) { _, n ->
            when (items[n]) {
                "Copy", "Move" -> { clip = f; moving = items[n] == "Move"; render() }
                "Rename" -> ask("New name", f.name) {
                    val to = File(f.parentFile, it)
                    check(!to.exists() && f.renameTo(to)) { "Couldn't rename" }
                }
                "Delete" -> AlertDialog.Builder(this).setMessage("Permanently delete ${f.name}?")
                    .setPositiveButton("Delete") { _, _ -> work("Deleting") { check(f.deleteRecursively()) } }
                    .setNegativeButton("Cancel", null).show()
                else -> upload(f)
            }
        }.show()
    }

    private fun paste(src: File) {
        val target = dir
        if ((target.path + "/").startsWith(src.path + "/")) return toast("Can't paste a folder into itself")
        val to = File(target, unique(src.name) { File(target, it).exists() })
        val move = moving
        clip = null
        work(if (move) "Moving" else "Copying") {
            if (!move || !src.renameTo(to)) {
                check(src.copyRecursively(to))
                if (move) src.deleteRecursively()
            }
        }
    }

    private fun open(f: File) {
        val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
        try {
            startActivity(Intent(Intent.ACTION_VIEW)
                .setDataAndType(FileProvider.getUriForFile(this, "app.shair.files", f), type)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: Exception) { toast("No app can open this file") }
    }

    // ---------- FTP client ----------
    private fun remoteTab() {
        if (!connected) { title.text = "Connect to an FTP server"; action("Connect") { connectDialog() }; return }
        title.text = "Remote: $remoteDir\nDownloads go to ${dir.path}"
        action("Up") { work("Loading") { ftp.changeToParentDirectory(); refresh() } }
        action("Refresh") { work("Loading") { refresh() } }
        action("Disconnect") { connected = false; io.execute { runCatching { ftp.disconnect() } }; render() }
        val files = remote
        rows(files.map { (if (it.isDirectory) "📁  " else "📄  ") + it.name }, { n ->
            val f = files[n]
            if (f.isDirectory) work("Loading") { check(ftp.changeWorkingDirectory(f.name)); refresh() }
            else download(f.name)
        })
    }

    private fun refresh() {
        remoteDir = ftp.printWorkingDirectory() ?: "/"
        remote = ftp.listFiles().filter { it.name != "." && it.name != ".." }
            .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
    }

    private fun connectDialog() {
        val prefs = getPreferences(MODE_PRIVATE)
        fun field(hint: String, value: String) = EditText(this).apply { this.hint = hint; setText(value); isSingleLine = true }
        val host = field("Address, e.g. 192.168.1.20", prefs.getString("host", "")!!)
        val port = field("Port", prefs.getString("port", "2121")!!).apply { inputType = InputType.TYPE_CLASS_NUMBER }
        val user = field("Username", prefs.getString("user", "phone")!!)
        val pass = field("Password", "").apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        val box = column().apply { listOf(host, port, user, pass).forEach { addView(it) } }
        AlertDialog.Builder(this).setTitle("Connect").setView(box).setPositiveButton("Connect") { _, _ ->
            val h = host.text.toString().trim()
            val p = port.text.toString().toIntOrNull() ?: 21
            val u = user.text.toString()
            val pw = pass.text.toString()
            prefs.edit().putString("host", h).putString("port", "$p").putString("user", u).apply()
            work("Connecting") {
                runCatching { ftp.disconnect() }
                ftp.connectTimeout = 10000
                ftp.defaultTimeout = 15000
                ftp.controlEncoding = "UTF-8"
                ftp.connect(h, p)
                check(ftp.login(u, pw)) { "Login failed" }
                ftp.enterLocalPassiveMode()
                ftp.setFileType(FTP.BINARY_FILE_TYPE)
                refresh()
                connected = true
            }
        }.show()
    }

    private fun download(name: String) {
        if (!hasAccess()) return askAccess()
        val folder = dir
        val safe = File(name).name
        work("Downloading $safe") {
            val out = File(folder, unique(safe) { File(folder, it).exists() })
            val ok = try { out.outputStream().use { ftp.retrieveFile(name, it) } }
                catch (e: Exception) { out.delete(); throw e }
            if (!ok) { out.delete(); error("Download failed") }
        }
    }

    private fun upload(f: File) = work("Sending ${f.name}") {
        val taken = ftp.listFiles().map { it.name }.toSet()
        val name = unique(f.name) { it in taken }
        check(f.inputStream().use { ftp.storeFile(name, it) }) { "Upload failed" }
        refresh()
    }

    // ---------- Host ----------
    private fun host() {
        val pass = ServerService.password
        val ips = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.filter { it is Inet4Address && it.isSiteLocalAddress }
        title.text = if (pass == null) "Sharing is off.\n\nTurning it on gives others on your network who have the password full read and write access to this phone's shared storage. FTP is not encrypted, so use trusted Wi-Fi only."
            else "Sharing is on\n\n" + ips.joinToString("\n") { "ftp://${it.hostAddress}:2121" }
                .ifEmpty { "No Wi-Fi or hotspot address found" } + "\n\nUsername: phone\nPassword: $pass"
        action(if (pass == null) "Start sharing" else "Stop sharing") {
            if (!hasAccess()) return@action askAccess()
            val i = Intent(this, ServerService::class.java)
            if (pass == null) {
                val rnd = java.security.SecureRandom()
                startForegroundService(i.putExtra("pass", "%06d".format(rnd.nextInt(1000000))))
            } else stopService(i)
            title.postDelayed({ render() }, 800)
        }
    }

    // ---------- Helpers ----------
    private fun ask(label: String, initial: String = "", job: (String) -> Unit) {
        val input = EditText(this).apply { setText(initial); isSingleLine = true }
        AlertDialog.Builder(this).setTitle(label).setView(input).setPositiveButton("OK") { _, _ ->
            val name = input.text.toString().trim()
            if (name.isEmpty() || '/' in name || name == "." || name == "..") toast("Invalid name")
            else work("Saving") { job(name) }
        }.setNegativeButton("Cancel", null).show()
    }

    private fun unique(name: String, exists: (String) -> Boolean): String {
        var result = name
        var n = 1
        while (exists(result)) result = "(${n++}) $name"
        return result
    }

    private fun size(b: Long) = android.text.format.Formatter.formatShortFileSize(this, b)

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (tab == 0 && dir != root) { dir = dir.parentFile!!; render() } else super.onBackPressed()
    }

    override fun onDestroy() { io.execute { runCatching { ftp.disconnect() } }; io.shutdown(); super.onDestroy() }
}
