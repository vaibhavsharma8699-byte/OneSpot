package com.onespot.launcher

import android.content.Context
import androidx.annotation.Keep
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.system.exitProcess

class ShizukuShellService : IShizukuShellService.Stub {

    @Keep constructor() : super()
    @Keep constructor(@Suppress("UNUSED_PARAMETER") context: Context) : super()

    override fun destroy() {
        exitProcess(0)
    }

    override fun runCommand(cmd: Array<String>): String {
        if (cmd.isEmpty()) return "ERR: Empty command"
        return try {
            val process = ProcessBuilder(*cmd)
                .redirectErrorStream(true)
                .start()
            val output = BufferedReader(InputStreamReader(process.inputStream)).use {
                it.readText()
            }.trim()
            val exitCode = process.waitFor()
            if (exitCode != 0 || output.startsWith("Error:", ignoreCase = true)) {
                "ERR ($exitCode): ${output.ifEmpty { "Command failed" }}"
            } else {
                output
            }
        } catch (e: Exception) {
            "ERR: ${e.message}"
        }
    }
}
