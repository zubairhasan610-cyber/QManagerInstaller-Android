package com.nextgenrouters.qminstaller

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.security.MessageDigest
import kotlin.concurrent.thread

object Cfg {
    const val PACKAGE_URL =
        "https://github.com/zubairhasan610-cyber/NextGenRouters-OneEXE/releases/download/qm-package-2026-12-06/qm_s.tar.gz"

    // SHA-256 of the qm_s.tar.gz that was inside the Windows installer. Empty string = skip the check.
    const val EXPECTED_SHA256 = "e72fe3242ede572171242b324843fa9be67b62a1f30a34475b5893bd8a04a799"

    const val TELNET_PORT = 23
    const val UPLOAD_PORT = 9000
    const val USER = "root"
    const val FACTORY_PASSWORD = "oelinux123"
    const val DEFAULT_NEW_PASSWORD = "sdxolympic"
    const val MIN_FREE_KB = 30000L
    const val LOGIN_FAIL = "login-failed"
}

class MainActivity : Activity() {

    private lateinit var sv: ScrollView
    private lateinit var ipField: EditText
    private lateinit var pwField: EditText
    private lateinit var newPwField: EditText
    private lateinit var ownCheck: CheckBox
    private lateinit var changePwCheck: CheckBox
    private lateinit var startBtn: Button
    private lateinit var pickBtn: Button
    private lateinit var openBtn: Button
    private lateinit var bar: ProgressBar
    private lateinit var status: TextView
    private lateinit var logView: TextView

    private val main = Handler(Looper.getMainLooper())
    private val logBuf = StringBuilder()
    private var localFile: Uri? = null
    @Volatile private var busy = false

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    // ---------------------------------------------------------------- UI

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        sv = ScrollView(this)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(24), dp(16), dp(32))
        sv.addView(root)

        fun label(t: String): TextView {
            val v = TextView(this)
            v.text = t
            v.textSize = 13f
            v.setPadding(0, dp(12), 0, dp(2))
            return v
        }
        fun edit(value: String): EditText {
            val e = EditText(this)
            e.setText(value)
            e.setSingleLine()
            return e
        }

        val title = TextView(this)
        title.text = "NextGen Routers • QManager ইনস্টলার"
        title.textSize = 20f
        title.setTypeface(null, Typeface.BOLD)
        root.addView(title)

        root.addView(label("রাউটারের IP (ফোন রাউটারের Wi-Fi বা LAN-এ থাকতে হবে)"))
        ipField = edit(guessGateway())
        root.addView(ipField)

        root.addView(label("রাউটারের বর্তমান root পাসওয়ার্ড"))
        pwField = edit(Cfg.FACTORY_PASSWORD)
        root.addView(pwField)

        changePwCheck = CheckBox(this)
        changePwCheck.text = "ইনস্টলের পর root পাসওয়ার্ড বদলান"
        changePwCheck.isChecked = true
        root.addView(changePwCheck)
        newPwField = edit(Cfg.DEFAULT_NEW_PASSWORD)
        root.addView(newPwField)

        ownCheck = CheckBox(this)
        ownCheck.text = "এই রাউটারটি আমার, এতে ইনস্টল করার অনুমতি আছে"
        root.addView(ownCheck)

        startBtn = Button(this)
        startBtn.text = "ইনস্টল শুরু করুন"
        startBtn.setOnClickListener { startInstall() }
        root.addView(startBtn)

        pickBtn = Button(this)
        pickBtn.text = "ইন্টারনেট ছাড়া: ফোন থেকে qm_s.tar.gz বেছে নিন"
        pickBtn.setOnClickListener { onPick() }
        root.addView(pickBtn)

        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.max = 100
        root.addView(bar)

        status = TextView(this)
        status.text = "প্রস্তুত"
        status.textSize = 15f
        status.setTypeface(null, Typeface.BOLD)
        root.addView(status)

        openBtn = Button(this)
        openBtn.text = "QManager ড্যাশবোর্ড খুলুন"
        openBtn.visibility = View.GONE
        openBtn.setOnClickListener {
            val url = openBtn.tag as? String
            if (url != null) startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
        root.addView(openBtn)

        logView = TextView(this)
        logView.typeface = Typeface.MONOSPACE
        logView.textSize = 11f
        logView.setTextIsSelectable(true)
        logView.setPadding(0, dp(12), 0, 0)
        root.addView(logView)

        setContentView(sv)
    }

    @Suppress("DEPRECATION")
    private fun guessGateway(): String {
        return try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val g = wm.dhcpInfo.gateway
            if (g == 0) "192.168.0.1"
            else "${g and 255}.${(g shr 8) and 255}.${(g shr 16) and 255}.${(g shr 24) and 255}"
        } catch (e: Exception) {
            "192.168.0.1"
        }
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun setStatus(t: String) { main.post { status.text = t } }

    private fun updateProgress(p: Int) {
        main.post { bar.isIndeterminate = false; bar.progress = p }
    }

    private fun log(t: String) {
        if (t.isEmpty()) return
        synchronized(logBuf) {
            logBuf.append(t)
            if (logBuf.length > 24000) logBuf.delete(0, logBuf.length - 20000)
        }
        main.post {
            logView.text = synchronized(logBuf) { logBuf.toString() }
            sv.post { sv.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun logln(t: String) = log(t + "\n")

    private val ansi = Regex("\u001B\\[[0-9;?]*[A-Za-z]")
    private val markerLine = Regex("[^\\n]*QMEND_[^\\n]*\\n?")
    private fun clean(s: String): String =
        s.replace(ansi, "").replace("\r", "").replace(markerLine, "")

    // ---------------------------------------------------------------- buttons

    @Suppress("DEPRECATION")
    private fun onPick() {
        if (busy) return
        if (localFile != null) {
            localFile = null
            pickBtn.text = "ইন্টারনেট ছাড়া: ফোন থেকে qm_s.tar.gz বেছে নিন"
            return
        }
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        startActivityForResult(i, 1)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode == 1 && resultCode == RESULT_OK && uri != null) {
            localFile = uri
            pickBtn.text = "ফোনের ফাইল নির্বাচিত ✓ (বাতিল করতে আবার চাপুন)"
        }
    }

    private fun startInstall() {
        if (busy) return
        val host = ipField.text.toString().trim()
        if (!Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(host)) { toast("সঠিক IP লিখুন"); return }
        if (!ownCheck.isChecked) { toast("টিক চিহ্ন দিন"); return }
        val changePw = changePwCheck.isChecked
        val newPw = newPwField.text.toString()
        if (changePw && !Regex("^[A-Za-z0-9_@#%+=.,:-]{6,32}$").matches(newPw)) {
            toast("নতুন পাসওয়ার্ড ৬-৩২ অক্ষর; শুধু ইংরেজি অক্ষর, সংখ্যা ও _@#%+=.,:-")
            return
        }
        val curPw = pwField.text.toString()

        busy = true
        startBtn.isEnabled = false
        openBtn.visibility = View.GONE
        bar.isIndeterminate = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        synchronized(logBuf) { logBuf.setLength(0) }
        log("")

        thread {
            try {
                install(host, curPw, changePw, newPw)
            } catch (e: Exception) {
                logln("\nত্রুটি: " + (e.message ?: e.javaClass.simpleName))
                setStatus("ব্যর্থ ✗")
            } finally {
                busy = false
                main.post {
                    startBtn.isEnabled = true
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }
    }

    // ---------------------------------------------------------------- package

    private fun sha256(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    private fun download(dest: File) {
        logln("GitHub থেকে ডাউনলোড হচ্ছে…")
        val c = URL(Cfg.PACKAGE_URL).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 30000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "NextGenRouters-QManager-Installer")
        try {
            if (c.responseCode != 200) throw IOException("HTTP " + c.responseCode)
            val total = c.contentLengthLong
            c.inputStream.use { ins ->
                dest.outputStream().use { os ->
                    val b = ByteArray(32768)
                    var got = 0L
                    var last = -1
                    while (true) {
                        val n = ins.read(b)
                        if (n < 0) break
                        os.write(b, 0, n)
                        got += n
                        if (total > 0) {
                            val p = (got * 100 / total).toInt()
                            if (p != last) { last = p; updateProgress(p) }
                        }
                    }
                }
            }
        } catch (e: IOException) {
            throw Exception("ডাউনলোড ব্যর্থ: ${e.message}। ইন্টারনেট আছে কি? না থাকলে 'ফোন থেকে ফাইল বেছে নিন' ব্যবহার করুন।")
        } finally {
            c.disconnect()
        }
    }

    private fun copyLocal(src: Uri, dest: File) {
        val ins = contentResolver.openInputStream(src) ?: throw Exception("ফাইল খোলা যায়নি")
        ins.use { i -> dest.outputStream().use { o -> i.copyTo(o) } }
    }

    // ---------------------------------------------------------------- install flow

    @Suppress("DEPRECATION")
    private fun install(host: String, curPw: String, changePw: Boolean, newPw: String) {
        // 1) get the package onto the phone (uses the normal/default network, e.g. mobile data)
        setStatus("প্যাকেজ প্রস্তুত করা হচ্ছে…")
        val pkg = File(cacheDir, "qm_s.tar.gz")
        val src = localFile
        if (src != null) { logln("ফোনের ফাইল ব্যবহার হচ্ছে"); copyLocal(src, pkg) } else download(pkg)
        val data = pkg.readBytes()
        val hash = sha256(data)
        logln("প্যাকেজ: ${data.size} বাইট\nSHA-256: $hash")
        if (data.size < 100000 || (data[0].toInt() and 0xFF) != 0x1f || (data[1].toInt() and 0xFF) != 0x8b) {
            throw Exception("ফাইলটি সঠিক .tar.gz নয়")
        }
        if (Cfg.EXPECTED_SHA256.isNotEmpty() && hash != Cfg.EXPECTED_SHA256) {
            throw Exception("প্যাকেজের SHA-256 মেলেনি। প্রত্যাশিত: ${Cfg.EXPECTED_SHA256}")
        }

        // 2) from here on talk to the router over Wi-Fi even if Android prefers mobile data
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val wifi = cm.allNetworks.firstOrNull {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
        if (wifi != null) cm.bindProcessToNetwork(wifi) else logln("সতর্কতা: Wi-Fi নেটওয়ার্ক পাওয়া যায়নি")
        try {
            talkToRouter(host, curPw, changePw, newPw, data, hash)
        } finally {
            cm.bindProcessToNetwork(null)
        }
    }

    private fun talkToRouter(host: String, curPw: String, changePw: Boolean, newPw: String, data: ByteArray, hash: String) {
        setStatus("রাউটারে লগইন…")
        var tn: Telnet? = null
        var lastErr = ""
        for (pw in linkedSetOf(curPw, Cfg.DEFAULT_NEW_PASSWORD, Cfg.FACTORY_PASSWORD)) {
            val t = Telnet(host)
            try {
                t.connect()
                if (t.login(Cfg.USER, pw)) { tn = t; break }
                lastErr = Cfg.LOGIN_FAIL
            } catch (e: IOException) {
                lastErr = e.message ?: "সংযোগ ব্যর্থ"
            }
            t.close()
            if (lastErr != Cfg.LOGIN_FAIL) break
        }
        val t = tn ?: throw Exception(
            if (lastErr == Cfg.LOGIN_FAIL) "লগইন হয়নি। root পাসওয়ার্ড সঠিক কি?"
            else "রাউটারে ($host:${Cfg.TELNET_PORT}) সংযোগ হয়নি: $lastErr। Wi-Fi/IP দেখুন, telnet চালু আছে কি?"
        )
        try {
            logln("লগইন সফল")

            setStatus("রাউটার পরীক্ষা…")
            val arch = t.exec("uname -m", 10000).text
            if (!arch.contains("armv7l")) throw Exception("এই রাউটার সমর্থিত নয়: " + clean(arch).trim())
            val df = t.exec("df -k /usrdata | awk 'END{print \$(NF-2)}'", 10000)
            val free = clean(df.text).lines().map { it.trim() }.filter { it.matches(Regex("\\d+")) }
                .lastOrNull()?.toLongOrNull()
            if (free != null && free < Cfg.MIN_FREE_KB) throw Exception("/usrdata-তে জায়গা কম ($free KB)")

            setStatus("ফাইল পাঠানো হচ্ছে…")
            t.exec("rm -rf /tmp/qm_s /tmp/qm_s.tar.gz /tmp/qm_s.b64", 20000)
            var ok = false
            if (t.exec("command -v nc >/dev/null 2>&1", 8000).code == 0) {
                ok = uploadNc(t, host, data, hash)
                if (!ok) logln("nc পদ্ধতি কাজ করেনি, base64 পদ্ধতিতে যাচ্ছি")
            } else {
                logln("রাউটারে nc নেই, base64 পদ্ধতি")
            }
            if (!ok) uploadB64(t, data, hash)
            logln("ফাইল রাউটারে পৌঁছেছে, SHA-256 মিলেছে")

            setStatus("ইনস্টল চলছে… (কয়েক মিনিট লাগতে পারে)")
            val ins = t.exec("cd /tmp && tar xzf qm_s.tar.gz && cd qm_s && sh qm_b.sh install", 420000) { chunk ->
                log(clean(chunk))
            }
            if (ins.code != 0 || ins.text.contains("[XX]")) {
                setStatus("ইনস্টল ব্যর্থ ✗")
                logln("\nইনস্টলার ত্রুটি দেখিয়েছে। রাউটার রিবুট দেবেন না।")
                return
            }

            var pwOk = true
            if (changePw) {
                setStatus("পাসওয়ার্ড বদলানো হচ্ছে…")
                pwOk = changePassword(t, newPw)
                logln(if (pwOk) "\nroot পাসওয়ার্ড বদলানো হয়েছে" else "\nসতর্কতা: পাসওয়ার্ড বদল নিশ্চিত হয়নি")
            }

            updateProgress(100)
            if (pwOk) setStatus("ইনস্টল সম্পন্ন ✓") else setStatus("ইনস্টল সম্পন্ন, পাসওয়ার্ড অনিশ্চিত ⚠")
            val url = "http://$host:8888"
            logln("ড্যাশবোর্ড: $url (ব্রাউজারে খুলতে মোবাইল ডেটা বন্ধ রাখুন)")
            logln(if (!pwOk) "পাসওয়ার্ড নিশ্চিত হয়নি, তাই রিবুট দেবেন না।" else "রিবুট দিতে চাইলে হাতে দিন।")
            main.post { openBtn.tag = url; openBtn.visibility = View.VISIBLE }
        } finally {
            t.close()
        }
    }

    private fun remoteHash(t: Telnet): String? {
        val r = t.exec("sha256sum /tmp/qm_s.tar.gz 2>/dev/null | cut -d' ' -f1", 60000)
        return Regex("[0-9a-f]{64}").find(r.text)?.value
    }

    /** Router listens with nc, phone connects and streams the file. Returns true if the hash matches. */
    private fun uploadNc(t: Telnet, host: String, data: ByteArray, hash: String): Boolean {
        t.clear()
        t.send("nc -l -p ${Cfg.UPLOAD_PORT} > /tmp/qm_s.tar.gz\n")
        Thread.sleep(1500)
        var sent = false
        var err = ""
        for (attempt in 1..6) {
            try {
                Socket().use { s ->
                    s.connect(InetSocketAddress(host, Cfg.UPLOAD_PORT), 4000)
                    val os = s.getOutputStream()
                    var off = 0
                    var last = -1
                    while (off < data.size) {
                        val n = minOf(32768, data.size - off)
                        os.write(data, off, n)
                        off += n
                        val p = (off.toLong() * 100 / data.size).toInt()
                        if (p != last) { last = p; updateProgress(p) }
                    }
                    os.flush()
                    s.shutdownOutput()
                    Thread.sleep(800)
                }
                sent = true
                break
            } catch (e: IOException) {
                err = e.message ?: ""
                Thread.sleep(700)
            }
        }
        if (!sent) {
            t.send("\u0003")
            Thread.sleep(600)
            logln("পোর্ট ${Cfg.UPLOAD_PORT}-এ সংযোগ হয়নি ($err)")
            return false
        }
        Thread.sleep(1500)
        var r = t.exec("true", 12000)
        if (r.code == -999) {
            t.send("\u0003")
            Thread.sleep(600)
            r = t.exec("true", 8000)
        }
        val h = remoteHash(t)
        if (h != hash) { logln("nc: রাউটারের SHA-256 মেলেনি"); return false }
        return true
    }

    /** Fallback: push base64 text through the telnet session itself (slow, but needs no extra port). */
    private fun uploadB64(t: Telnet, data: ByteArray, hash: String) {
        logln("base64 পদ্ধতিতে পাঠানো হচ্ছে (ধীর, অপেক্ষা করুন)…")
        updateProgress(0)
        t.exec("rm -f /tmp/qm_s.b64 /tmp/qm_s.tar.gz", 15000)
        t.exec("stty -echo", 8000)
        t.clear()
        t.send("cat > /tmp/qm_s.b64\n")
        Thread.sleep(600)
        val enc = Base64.encode(data, Base64.NO_WRAP)
        val os = BufferedOutputStream(t.rawOut(), 65536)
        var p = 0
        var last = -1
        while (p < enc.size) {
            val n = minOf(76, enc.size - p)
            os.write(enc, p, n)
            os.write(10)
            p += n
            val pct = (p.toLong() * 100 / enc.size).toInt()
            if (pct != last) { last = pct; updateProgress(pct) }
        }
        os.flush()
        t.send("\u0004")
        Thread.sleep(800)
        val r = t.exec(
            "stty echo; base64 -d /tmp/qm_s.b64 > /tmp/qm_s.tar.gz; _r=\$?; rm -f /tmp/qm_s.b64; test \$_r -eq 0",
            120000
        )
        if (r.code != 0) throw Exception("base64 ডিকোড ব্যর্থ")
        if (remoteHash(t) != hash) throw Exception("রাউটারে ফাইলের SHA-256 মেলেনি")
    }

    private fun changePassword(t: Telnet, pw: String): Boolean {
        if (t.exec("command -v chpasswd >/dev/null 2>&1", 8000).code == 0) {
            t.exec("stty -echo", 8000)
            val r = t.exec("printf 'root:%s\\n' '$pw' | chpasswd", 15000)
            t.exec("stty echo", 8000)
            return r.code == 0
        }
        t.clear()
        t.send("stty -echo\n")
        t.send("passwd root\n")
        if (t.expect(Regex("(?i)assword:"), 8000) == null) return false
        t.send(pw + "\n")
        if (t.expect(Regex("(?i)assword:"), 8000) == null) return false
        t.send(pw + "\n")
        val r = t.expect(Regex("(?i)(updated|changed|success)"), 10000)
        t.exec("stty echo", 8000)
        return r != null
    }
}
