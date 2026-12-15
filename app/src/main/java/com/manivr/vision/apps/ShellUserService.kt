package com.manivr.vision.apps

import com.manivr.vision.IShellService
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.system.exitProcess

class ShellUserService : IShellService.Stub() {

    override fun exec(command: String): Int {
        return try {
            val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
            process.waitFor()
        } catch (_: Exception) {
            -1
        }
    }

    override fun execOutput(command: String): String {
        return try {
            val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
            val out = BufferedReader(InputStreamReader(process.inputStream)).use { it.readText() }
            val err = BufferedReader(InputStreamReader(process.errorStream)).use { it.readText() }
            process.waitFor()
            if (out.isNotEmpty()) out else err
        } catch (e: Exception) {
            e.message ?: "exec error"
        }
    }

    override fun destroy() {
        exitProcess(0)
    }
}
