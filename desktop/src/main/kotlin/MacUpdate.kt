import com.sun.jna.NativeLibrary
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

internal data class MacRelease(val version: String, val size: Long, val sha: String) {
    val url get() = "https://github.com/shoosman/bookapp/releases/download/macos/Chtets-$version-arm64.dmg"
}

internal object MacUpdate {
    const val channel = "https://api.github.com/repos/shoosman/bookapp/releases/tags/macos"
    private const val id = "com.shoosman.chtets"
    private val filename = Regex("""Chtets-([0-9]{1,6}\.[0-9]{1,6}\.[0-9]{1,8})-arm64\.dmg""")
    private val digest = Regex("sha256:[a-f0-9]{64}")
    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
            .followSslRedirects(false).build()
    }
    val version: String = System.getProperty("jpackage.app-version") ?: "dev"

    private fun compare(a: String, b: String): Int {
        val x = a.split('.').map { it.toInt() }
        val y = b.split('.').map { it.toInt() }
        require(x.size == 3 && y.size == 3)
        return x.indices.firstNotNullOfOrNull { x[it].compareTo(y[it]).takeIf { n -> n != 0 } } ?: 0
    }

    fun latest(json: String, current: String): MacRelease? {
        val response = JSONObject(json)
        check(response.getString("tag_name") == "macos" && !response.getBoolean("draft"))
        val assets = response.getJSONArray("assets")
        val newest = (0 until assets.length()).mapNotNull { i ->
            val item = assets.getJSONObject(i)
            val v = filename.matchEntire(item.getString("name"))?.groupValues?.get(1) ?: return@mapNotNull null
            if (item.optString("state") != "uploaded") return@mapNotNull null
            MacRelease(v, item.getLong("size"), item.optString("digest"))
        }.maxWithOrNull { a, b -> compare(a.version, b.version) } ?: error("Нет готовой сборки для Mac.")
        check(digest.matches(newest.sha) && newest.size in 1..536870912L) { "Не удалось проверить данные выпуска." }
        return newest.takeIf { compare(it.version, current) > 0 }
    }

    private fun request(url: String) = client.newCall(Request.Builder().url(url)
        .header("User-Agent", "Chtets-macOS/$version").header("Cache-Control", "no-cache").build())

    fun checkNow(current: String = version): MacRelease? {
        check(System.getProperty("os.arch") in setOf("aarch64", "arm64")) { "Доступны сборки для Apple Silicon." }
        return request(channel).execute().use {
            check(it.isSuccessful) { "GitHub вернул ошибку ${it.code}. Повторите проверку позже." }
            latest(requireNotNull(it.body).string(), current)
        }
    }

    fun save(input: InputStream, image: File, release: MacRelease, progress: (Int) -> Unit) {
        val hash = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(128 * 1024)
        var received = 0L
        var last = -1
        image.outputStream().buffered().use { out ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                received += n
                check(received <= release.size) { "Превышен размер обновления." }
                hash.update(buf, 0, n)
                out.write(buf, 0, n)
                val percent = (received * 100 / release.size).toInt()
                if (percent != last) { last = percent; progress(percent) }
            }
        }
        check(received == release.size && "sha256:" + java.util.HexFormat.of().formatHex(hash.digest()) == release.sha) {
            "Файл не прошёл проверку SHA-256. Загрузите обновление заново."
        }
    }

    fun download(release: MacRelease, image: File, progress: (Int) -> Unit) {
        request(release.url).execute().use {
            check(it.isSuccessful) { "Не удалось скачать обновление. Код ${it.code}." }
            save(requireNotNull(it.body).byteStream(), image, release, progress)
        }
    }

    private fun runTool(vararg args: String): String {
        val p = ProcessBuilder(*args).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().use { it.readText().trim() }
        check(p.waitFor() == 0) { "Ошибка ${File(args[0]).name}. ${out.take(280)}" }
        return out
    }

    private fun field(app: File, name: String) = runTool("/usr/bin/plutil", "-extract", name,
        "raw", File(app, "Contents/Info.plist").path)

    fun installed(): File {
        val app = generateSequence(File(System.getProperty("java.home"))) { it.parentFile }
            .firstOrNull { it.extension == "app" } ?: error("Запустите установленный Чтец.")
        check(!app.path.startsWith("/Volumes/") && !app.path.contains("/AppTranslocation/") &&
            app.parentFile.canWrite() && !Files.isSymbolicLink(app.toPath())) {
            "Перенесите Чтец в «Программы» и откройте его оттуда."
        }
        check(field(app, "CFBundleIdentifier") == id && field(app, "CFBundleShortVersionString") == version)
        return app
    }

    fun stage(image: File, target: File, expected: String) {
        val mount = Files.createTempDirectory("chtets-volume-").toFile()
        try {
            runTool("/usr/bin/hdiutil", "attach", "-readonly", "-nobrowse", "-noautoopen",
                "-mountpoint", mount.path, image.path)
            try {
                val source = File(mount, "Chtets.app")
                check(source.isDirectory && !Files.isSymbolicLink(source.toPath()))
                runTool("/usr/bin/ditto", source.path, target.path)
            } finally {
                runTool("/usr/bin/hdiutil", "detach", mount.path)
            }
        } finally {
            mount.delete()
        }
        check(field(target, "CFBundleIdentifier") == id && field(target, "CFBundleShortVersionString") == expected &&
            field(target, "CFBundleExecutable") == "Chtets") { "В образе другая версия приложения." }
        runTool("/usr/bin/codesign", "--verify", "--deep", "--strict", "-R=identifier \"$id\"", target.path)
    }

    // Swap two directories on the same filesystem without a window where the app is missing.
    private fun swap(app: File, staged: File) {
        val rename = NativeLibrary.getInstance("System").getFunction("renamex_np")
        check(rename.invokeInt(arrayOf(app.path, staged.path, 2)) == 0) {
            "macOS не разрешила заменить Чтец. Проверьте права на папку приложения."
        }
    }

    private fun marker(token: String) = File(System.getProperty("user.home"), "Library/Caches/chtets-$token.ready")

    fun signalReady() {
        val token = System.getenv("CHTETS_UPDATE_TOKEN") ?: return
        if (runCatching { UUID.fromString(token).toString() }.getOrNull() == token) {
            installed()
            marker(token).createNewFile()
        }
    }

    fun launch(app: File): Process {
        val token = UUID.randomUUID().toString()
        val ready = marker(token)
        val command = ProcessBuilder(File(app, "Contents/MacOS/Chtets").path).directory(File(System.getProperty("user.home")))
        command.environment()["CHTETS_UPDATE_TOKEN"] = token
        command.redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD)
        val child = command.start()
        try {
            repeat(450) {
                if (ready.isFile && child.isAlive) return child
                check(child.isAlive) { "Новая версия завершилась при запуске." }
                Thread.sleep(100)
            }
            error("Новая версия не ответила за 45 секунд.")
        } catch (e: Throwable) {
            if (child.isAlive) child.destroyForcibly().waitFor()
            throw e
        } finally {
            ready.delete()
        }
    }

    fun replace(app: File, staged: File, start: (File) -> Process = ::launch): Process {
        swap(app, staged)
        try {
            return start(app)
        } catch (e: Throwable) {
            try { swap(app, staged) } catch (rollback: Throwable) {
                throw RestoreFailure("Старая версия сохранена в ${staged.path}", rollback)
            }
            throw IllegalStateException("Восстановлена предыдущая версия. ${e.message}", e)
        }
    }

    class RestoreFailure(message: String, cause: Throwable) : Exception(message, cause)

    fun clean(dir: File) {
        // Never follow symlinks inside an application bundle.
        runCatching { Files.walk(dir.toPath()).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        } }
    }
}
