package com.viewshift.panel

import java.io.BufferedReader
import java.io.InputStreamReader
import rikka.shizuku.IPrivilegedService
import kotlin.system.exitProcess

class ShellUserService : IPrivilegedService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun execCommand(command: String): String {
        return try {
            val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
            val out = BufferedReader(InputStreamReader(process.inputStream)).readText()
            val err = BufferedReader(InputStreamReader(process.errorStream)).readText()
            process.waitFor()
            if (err.isNotBlank()) "$out\nERR: $err".trim() else out.trim()
        } catch (e: Exception) {
            "ERR: ${e.message}"
        }
    }
}
