package com.local.ktv

import android.content.Context
import android.os.Environment
import android.util.Log
import java.io.File
import java.io.FileOutputStream

/**
 * 麦动 KTV 的存储命名空间。
 *
 * ⚠️ **历史实现把根目录写死成 `/storage/emulated/0/MaidongKTV`**，在部分定制 TV 盒子
 * （极米 H1S / GMUI2.0 / Android 5.1.1 = API 22）上该路径不可写：`ensureDirectories()`
 * 里 `check(it.exists() || it.mkdirs())` 失败抛异常，**App 一打开就闪退**。
 *
 * 现在改为**运行时解析**：按「设备真实外部存储根 → 历史硬编码路径 → App 私有外部目录 →
 * 内部目录」顺序挑第一个真正**可创建且可写**的目录，保证目录一定建得出来，
 * 曲库/下载/状态不因存储差异而不可用。
 *
 * 调用约定：`Application.attachBaseContext` 里**最先**调用 [init]，早于任何 AppPaths 访问。
 */
object AppPaths {
    private const val TAG = "AppPaths"

    /** 历史路径（作为候选之一保留，并与老版本数据保持兼容）。 */
    const val ROOT_PATH = "/storage/emulated/0/MaidongKTV"

    /** 与 MainActivity 共用的 SharedPreferences 名：歌曲存储位置必须在 [init] 阶段可读。 */
    private const val PREFS_NAME = "ktv"
    private const val KEY_SONG_STORAGE_ROOT = "song_storage_root"

    @Volatile private var baseDir: File = File(ROOT_PATH)

    /**
     * 歌曲文件（本地歌曲 / 下载歌曲 / 导入目录）的根目录。
     * 未在设置里自定义时与 [root] 相同；用户选择 U 盘/其他路径后只迁移歌曲目录，
     * 状态、曲库数据库、录音等仍留在 [root]（U 盘拔出时 App 还能正常启动）。
     */
    @Volatile private var songRootDir: File = File(ROOT_PATH)

    /** 命中的候选标识（诊断用）。 */
    @Volatile private var resolvedBy: String = "default(not-initialized)"

    /** 歌曲存储根目录的来源标识（诊断用）。 */
    @Volatile private var songResolvedBy: String = "default"

    /** 用户配置的歌曲存储位置（SharedPreferences 里的原始值，空串表示默认）。 */
    @Volatile private var configuredSongPath: String = ""

    /** 全部候选的探测结果（诊断用）。 */
    @Volatile private var probeResult: String = ""

    val root: File get() = baseDir

    /** 歌曲目录（本地歌曲/下载歌曲/导入）实际生效的根目录。 */
    val songRoot: File get() = songRootDir
    val stateFile: File get() = File(root, "state.json")
    val songsDir: File get() = File(songRoot, "songs")
    val importDir: File get() = File(songRoot, "import")
    val catalogFile: File get() = File(root, "catalog.json")
    val recordsDir: File get() = File(root, "records")
    val moviesDir: File get() = File(root, "movies")
    val appsDir: File get() = File(root, "apps")
    val backupDir: File get() = File(root, "backup")
    val databaseDir: File get() = File(root, "database")
    val databaseFile: File get() = File(databaseDir, "muse.db")
    val videoDir: File get() = File(songRoot, "video")
    val cloudSongsDir: File get() = File(videoDir, "cloud-song")

    /** App 状态的默认根目录（[init] 解析出的可写根，不受歌曲存储位置影响）。 */
    fun defaultRoot(): File = baseDir

    /** 用户在设置里配置的歌曲存储位置；空串表示使用默认。 */
    fun configuredSongStoragePath(): String = configuredSongPath

    /**
     * 全部可能存放已下载歌曲的目录：当前生效的 [cloudSongsDir] 在前，
     * 默认根目录下的历史下载目录在后（切换存储位置前下载的歌曲仍能被扫描/复用）。
     */
    fun cloudSongDirs(): List<File> {
        val current = cloudSongsDir
        val legacy = File(baseDir, "video/cloud-song")
        return if (legacy.absolutePath == current.absolutePath) listOf(current) else listOf(current, legacy)
    }

    /** 设置页「歌曲存储位置」副标题。 */
    fun songStorageSummary(): String = when {
        configuredSongPath.isEmpty() || configuredSongPath == baseDir.absolutePath ->
            "默认：${baseDir.absolutePath}"
        configuredSongPath == songRootDir.absolutePath -> "自定义：$configuredSongPath"
        else -> "默认（原路径不可用：$configuredSongPath）"
    }

    /** 实际使用的根目录与候选探测结果（单行，便于远程日志检索）。 */
    fun storageFacts(context: Context): String {
        val env = runCatching { Environment.getExternalStorageDirectory()?.absolutePath }.getOrNull()
        val envState = runCatching { Environment.getExternalStorageState() }.getOrNull()
        val extFiles = runCatching { context.getExternalFilesDir(null)?.absolutePath }.getOrNull()
        val files = runCatching { context.filesDir?.absolutePath }.getOrNull()
        return buildString {
            append("root=").append(baseDir.absolutePath)
            append(" by=").append(resolvedBy)
            append(" writable=").append(runCatching { baseDir.canWrite() }.getOrDefault(false))
            append(" songRoot=").append(songRootDir.absolutePath)
            append(" songBy=").append(songResolvedBy)
            append(" env=").append(env)
            append(" envState=").append(envState)
            append(" extFiles=").append(extFiles)
            append(" files=").append(files)
            append(" probe=[").append(probeResult).append(']')
        }
    }

    /**
     * 解析出一个**真正可写**的根目录。可重复调用（幂等）。
     * 放在 `Application.attachBaseContext` 最前面，保证后续任何 AppPaths 访问都拿到正确值。
     */
    fun init(context: Context) {
        if (resolvedBy != "default(not-initialized)") return
        val app = runCatching { context.applicationContext }.getOrDefault(context)

        val candidates = LinkedHashMap<String, File>()
        runCatching { Environment.getExternalStorageDirectory() }.getOrNull()?.let {
            candidates["env(${it.absolutePath})"] = File(it, "MaidongKTV")
        }
        candidates["legacy($ROOT_PATH)"] = File(ROOT_PATH)
        runCatching { app.getExternalFilesDir(null) ?: app.filesDir }.getOrNull()?.let {
            candidates["private(${it.absolutePath})"] = File(it, "MaidongKTV")
        }
        runCatching { app.filesDir }.getOrNull()?.let {
            candidates["internal(${it.absolutePath})"] = File(it, "MaidongKTV")
        }

        val envState = runCatching { Environment.getExternalStorageState() }.getOrNull() ?: "?"
        val report = StringBuilder()
        candidates.forEach { (tag, dir) ->
            val ok = runCatching { (dir.isDirectory || dir.mkdirs()) && dir.canWrite() }
                .getOrDefault(false)
            if (report.isNotEmpty()) report.append("; ")
            report.append(tag).append('=').append(if (ok) "ok" else "fail")
            if (ok && resolvedBy == "default(not-initialized)") {
                baseDir = dir
                resolvedBy = tag
            }
        }
        probeResult = report.toString()

        // 歌曲存储位置（设置里可选 U 盘/自定义路径）。读取失败或目标不可用（如 U 盘未插入）
        // 时回退到默认根目录，保证 App 一定能启动；配置本身保留，U 盘插回重启即恢复。
        val customSongPath = runCatching {
            app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_SONG_STORAGE_ROOT, "").orEmpty()
        }.getOrDefault("").trim().trimEnd('/')
        configuredSongPath = customSongPath
        val customSongDir = customSongPath.takeIf(String::isNotEmpty)?.let { File(it) }
        val customIsDefault = customSongDir == null || customSongDir.absolutePath == baseDir.absolutePath
        songRootDir = if (customSongDir != null && !customIsDefault && isUsableRoot(customSongDir)) {
            songResolvedBy = "custom(${customSongDir.absolutePath})"
            customSongDir
        } else {
            songResolvedBy = when {
                customIsDefault -> "default"
                else -> "fallback-unavailable($customSongPath)"
            }
            baseDir
        }
        Log.i(TAG, "storage root = ${baseDir.absolutePath} by=$resolvedBy envState=$envState")
        Log.i(TAG, "song storage = ${songRootDir.absolutePath} by=$songResolvedBy " +
            "configured=$customSongPath")
        Log.i(TAG, "storage probe  = $probeResult")
    }

    /** 建目录。**永不抛异常**：存储不可用时只返回 false 并记录，由上层给出明确提示，而不是闪退。 */
    fun ensureDirectories(): Boolean {
        var allOk = true
        listOf(root, songsDir, importDir, recordsDir, moviesDir, appsDir, backupDir,
            databaseDir, videoDir, cloudSongsDir).forEach { dir ->
            val ok = runCatching { dir.exists() || dir.mkdirs() }.getOrDefault(false)
            if (!ok) {
                allOk = false
                Log.w(TAG, "cannot create directory: ${dir.absolutePath}")
            }
        }
        return allOk
    }

    /** The original IJK binary creates this log folder internally; remove it after native startup. */
    fun removeNativeLegacyLogDirectory() {
        val env = runCatching { Environment.getExternalStorageDirectory()?.absolutePath }.getOrNull()
            ?: "/storage/emulated/0"
        runCatching { File("$env/muse").deleteRecursively() }
    }

    /**
     * 切换歌曲存储位置（设置页调用）。
     *
     * `path` 为空或等于默认根目录时恢复默认；否则必须**真实可写**才生效。
     * 仅切换 songs/import/video/cloud-song 这几个歌曲目录，状态/曲库 DB 等仍在 [root]。
     * 返回 false 表示目标位置不可写（调用方应提示用户）。
     */
    fun setSongStorageRoot(context: Context, path: String?): Boolean {
        val app = runCatching { context.applicationContext }.getOrDefault(context)
        val clean = path?.trim()?.trimEnd('/').orEmpty()
        val useDefault = clean.isEmpty() || File(clean).absolutePath == baseDir.absolutePath
        val prefs = runCatching { app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }.getOrNull()
        if (useDefault) {
            songRootDir = baseDir
            songResolvedBy = "default"
            configuredSongPath = ""
            runCatching { prefs?.edit()?.remove(KEY_SONG_STORAGE_ROOT)?.apply() }
        } else {
            val dir = File(clean)
            if (!isUsableRoot(dir)) return false
            songRootDir = dir
            songResolvedBy = "custom(${dir.absolutePath})"
            configuredSongPath = dir.absolutePath
            runCatching { prefs?.edit()?.putString(KEY_SONG_STORAGE_ROOT, dir.absolutePath)?.apply() }
        }
        Log.i(TAG, "song storage switched: root=${songRootDir.absolutePath} by=$songResolvedBy")
        return ensureDirectories()
    }

    /** 目标目录是否「现在真的能建且能写」（小文件探针，避免 U 盘只读/配额问题被 canWrite 漏判）。 */
    private fun isUsableRoot(dir: File): Boolean = runCatching {
        if (!(dir.isDirectory || dir.mkdirs()) || !dir.canWrite()) return@runCatching false
        val probe = File(dir, ".maidong_probe.tmp")
        val wrote = runCatching { probe.writeBytes(ByteArray(512)) }.isSuccess
        runCatching { probe.delete() }
        wrote
    }.getOrDefault(false)

    /**
     * 枚举可用来存歌曲的外部存储卷（U 盘 / SD 卡）根目录。
     *
     * ⚠️ 里面有 `/storage` 目录遍历与 `/proc/mounts` 读取，老 ROM 上的失效挂载点可能让
     * `listFiles()` 阻塞 —— **必须在后台线程调用**。
     */
    fun externalVolumeRoots(context: Context): List<File> {
        val out = LinkedHashMap<String, File>()
        val primary = runCatching { Environment.getExternalStorageDirectory()?.absolutePath }.getOrNull()
        fun add(path: String?) {
            val clean = path?.trim()?.trimEnd('/').orEmpty()
            if (clean.isEmpty() || clean == "/" || clean == "/storage" || clean == "/mnt") return
            if (clean == primary) return
            if (clean.startsWith("/storage/emulated") || clean.startsWith("/storage/self")) return
            if (clean.startsWith("/mnt/media_rw") || clean.startsWith("/mnt/secure") ||
                clean.startsWith("/mnt/obb") || clean.startsWith("/mnt/runtime") ||
                clean.startsWith("/mnt/shell") || clean.startsWith("/mnt/expand") ||
                clean.startsWith("/mnt/user") || clean == "/mnt/sdcard") return
            val dir = File(clean)
            if (!dir.isDirectory) return
            out[clean] = dir
        }
        // 1) 系统登记的外部存储卷（API 19+，U 盘/SD 卡会出现在这里）
        runCatching {
            context.getExternalFilesDirs(null).orEmpty().forEach { dir ->
                val full = dir?.absolutePath ?: return@forEach
                val cut = full.indexOf("/Android/")
                add(if (cut > 0) full.substring(0, cut) else full)
            }
        }
        // 2) /storage 下的挂载点（U 盘常见：/storage/usbdisk、/storage/XXXX-XXXX 等）
        runCatching {
            File("/storage").listFiles().orEmpty().forEach { child -> add(child.absolutePath) }
        }
        // 3) /proc/mounts 里的可移动存储（老 ROM 常挂在 /mnt/usbhost1、/mnt/sda1 等）
        runCatching {
            val fsTypes = setOf(
                "vfat", "exfat", "ntfs", "ntfs3", "fuseblk", "texfat", "fuse", "fusefs", "iso9660", "udf",
            )
            File("/proc/mounts").readLines().forEach { line ->
                val parts = line.split(Regex("\\s+"))
                if (parts.size < 3) return@forEach
                val point = parts[1]
                val fs = parts[2].lowercase(java.util.Locale.ROOT)
                if (fs !in fsTypes) return@forEach
                if (!point.startsWith("/storage/") && !point.startsWith("/mnt/")) return@forEach
                add(point)
            }
        }
        return out.values.toList()
    }

    private fun size(text: Long): String =
        String.format(java.util.Locale.ROOT, "%.2fGB", text / 1024.0 / 1024.0 / 1024.0)

    /**
     * 真实写入探针：写 [sizeMB] 兆再删掉，验证「**现在真的能写**」。
     *
     * `usableSpace` 只反映**块空间**；inode 耗尽、配额、FUSE/ROM 限制都会返回 ENOSPC
     * 但 still 报着几 GB 可用 —— 所以判断"是不是空间问题"必须靠真实写入，而不是看数字。
     */
    fun probeWrite(dir: File, sizeMB: Int = 8): String = runCatching {
        val probe = File(dir, ".write_probe.tmp")
        try {
            val buffer = ByteArray(1024 * 1024)
            FileOutputStream(probe).use { out ->
                repeat(sizeMB) { out.write(buffer) }
                out.flush()
                out.fd.sync()
            }
            "ok(${sizeMB}MB)"
        } finally {
            runCatching { probe.delete() }
        }
    }.getOrElse { "${it.javaClass.simpleName}: ${it.message}" }

    private fun mountLines(): String = runCatching {
        File("/proc/mounts").readLines()
            .filter { line ->
                line.contains("sdcard") || line.contains("/data ") ||
                    line.contains("/storage") || line.contains("/mnt")
            }
            .take(12)
            .joinToString(" | ") { it.substringBefore(" ").trim() }
    }.getOrNull() ?: "(unreadable)"

    /** 一次性诊断串：空间、真实可写性、挂载点。失败时上报远程日志并显示在界面上。 */
    fun diagnose(): String {
        val dir = databaseDir
        val free = runCatching { dir.usableSpace }.getOrDefault(0L)
        val total = runCatching { dir.totalSpace }.getOrDefault(0L)
        val envState = runCatching { Environment.getExternalStorageState() }.getOrNull()
        return "root=${root.absolutePath} free=${size(free)} total=${size(total)} " +
            "envState=$envState probe=${probeWrite(dir)} mounts=[${mountLines()}]"
    }
}
