package com.ywr.waypoint.core.base

import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 设置页「导出日志」：把日志、崩溃报告和一份环境信息打成一个 zip。只在用户主动导出时调用，不联网。 */
object LogExport {
    const val INFO_ENTRY = "info.txt"

    /**
     * @param info 环境信息（版本、机型、系统、语言、时区…），写成 [INFO_ENTRY]
     * @param logs 日志文件，放进 `logs/`
     * @param crashes 崩溃报告，放进 `crashes/`
     * @return 写进去的条目数
     */
    fun writeZip(out: OutputStream, info: String, logs: List<File>, crashes: List<File>): Int {
        var count = 0
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry(INFO_ENTRY))
            zip.write(info.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            count++
            for ((dir, files) in listOf("logs" to logs, "crashes" to crashes)) {
                for (f in files) {
                    if (!f.isFile) continue
                    zip.putNextEntry(ZipEntry("$dir/${f.name}").apply { time = f.lastModified() })
                    f.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                    count++
                }
            }
        }
        return count
    }
}
