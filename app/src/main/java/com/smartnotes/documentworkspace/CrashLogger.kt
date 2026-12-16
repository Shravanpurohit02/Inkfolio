package com.smartnotes.documentworkspace

import android.content.Context
import android.os.Build
import android.os.Environment
import java.io.File
import java.io.FileWriter
import java.io.PrintWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val DATE_FORMAT =
    SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault())

/**
 * Installs a default uncaught exception handler that writes crash reports
 * to the Downloads directory so they are visible in any file manager
 * (no root or adb required).
 *
 * Reports are saved to: Downloads/Inkfolio/crash_reports/crash_<timestamp>.txt
 * Performance log:    Downloads/Inkfolio/performance_log.txt
 */
object CrashLogger {

    private val ROOT_DIR_NAME = "Inkfolio"
    private val CRASH_DIR_NAME = "crash_reports"

    /**
     * Call this as early as possible (first line of onCreate) to capture
     * crashes during app startup.
     */
    fun install(context: Context) {
        val crashDir = getCrashDir(context)
        crashDir.mkdirs()

        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()

        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            writeReport(context, crashDir, thread, throwable)

            // Pass to the previous handler so the app still crashes
            // (Android shows the "App keeps stopping" dialog).
            if (previousHandler != null) {
                previousHandler.uncaughtException(thread, throwable)
            }
        }
    }

    private fun getCrashDir(context: Context): File {
        // Prefer the public Downloads directory so the file is visible
        // in any file manager without root or adb.
        val downloadsDir =
            Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS
            )
        return File(File(downloadsDir, ROOT_DIR_NAME), CRASH_DIR_NAME)
    }

    private fun writeReport(
        context: Context,
        crashDir: File,
        thread: Thread?,
        throwable: Throwable
    ) {
        val timestamp = System.currentTimeMillis()
        val dateStr = DATE_FORMAT.format(Date(timestamp))
        val reportFile = File(crashDir, "crash_${timestamp}.txt")

        try {
            FileWriter(reportFile).use { fw ->
                PrintWriter(fw).use { pw ->
                    pw.println("=== Inkfolio Crash Report ===")
                    pw.println("Timestamp: $dateStr")
                    pw.println("Android Version: ${Build.VERSION.SDK_INT} (${Build.VERSION.RELEASE})")
                    pw.println("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
                    pw.println("Thread: ${thread?.name ?: "unknown"}")
                    pw.println("Exception: ${throwable::class.java.name}")
                    pw.println("Message: ${throwable.message ?: "no message"}")
                    pw.println()
                    pw.println("=== Stack Trace ===")
                    throwable.printStackTrace(pw)

                    val cause = throwable.cause
                    if (cause != null) {
                        pw.println()
                        pw.println("=== Caused By ===")
                        pw.println("Exception: ${cause::class.java.name}")
                        pw.println("Message: ${cause.message ?: "no message"}")
                        cause.printStackTrace(pw)
                    }

                    pw.println()
                    pw.println("=== All Threads ===")
                    val allThreads = Thread.getAllStackTraces()
                    allThreads.forEach { (t, traces) ->
                        pw.println("Thread: ${t.name} (${t.state})")
                        traces.forEach { pw.println("  at $it") }
                        pw.println()
                    }
                }
            }
        } catch (_: Exception) {
            // Fallback to app-internal storage if Downloads is not writable.
            try {
                val internalDir =
                    File(context.filesDir, "crash_reports")
                internalDir.mkdirs()
                val fallbackFile = File(internalDir, "crash_${timestamp}.txt")
                FileWriter(fallbackFile).use { fw ->
                    PrintWriter(fw).use { pw ->
                        pw.println("=== Inkfolio Crash Report (Fallback) ===")
                        pw.println("Timestamp: $dateStr")
                        pw.println("Exception: ${throwable::class.java.name}")
                        pw.println("Message: ${throwable.message ?: "no message"}")
                        throwable.printStackTrace(pw)
                    }
                }
            } catch (_: Exception) {
                // If writing fails completely, there's nothing more we can do.
            }
        }
    }

    /**
     * Returns the log file path for the performance log in Downloads.
     */
    fun performanceLogFile(context: Context): File {
        val downloadsDir =
            Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS
            )
        return File(File(downloadsDir, ROOT_DIR_NAME), "performance_log.txt")
    }

    /**
     * Appends a performance timing entry to the performance log.
     * Use this to trace slow operations such as workspace/PDF loading.
     */
    fun logPerformance(context: Context, tag: String, message: String) {
        val logFile = performanceLogFile(context)
        // Ensure the parent directory exists
        logFile.parentFile.mkdirs()
        val line = "${DATE_FORMAT.format(Date())}  [$tag]  $message"
        try {
            FileWriter(logFile, true).use { fw ->
                fw.append(line)
                fw.append("\n")
            }
        } catch (_: Exception) {
            // Best-effort logging; ignore failures.
        }
    }
}
