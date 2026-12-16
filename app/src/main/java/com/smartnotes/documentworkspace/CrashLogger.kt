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
 * to the app's external files directory (accessible via file manager,
 * no root or adb required).
 *
 * Reports are saved to: Android/data/<package>/files/crash_reports/
 * Performance log:    Android/data/<package>/files/performance_log.txt
 */
object CrashLogger {

    private val CRASH_DIR_NAME = "crash_reports"

    /**
     * Call this as early as possible (first line of onCreate) to capture
     * crashes during app startup.
     */
    fun install(context: Context) {
        val externalFilesDir = context.getExternalFilesDir(null)
        val crashDir =
            if (externalFilesDir != null) {
                File(externalFilesDir, CRASH_DIR_NAME)
            } else {
                File(context.filesDir, CRASH_DIR_NAME)
            }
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
            // If writing the report fails, there's nothing more we can do.
        }
    }

    /**
     * Returns the log file path for the performance log.
     */
    fun performanceLogFile(context: Context): File {
        val externalFilesDir = context.getExternalFilesDir(null)
        return if (externalFilesDir != null) {
            File(externalFilesDir, "performance_log.txt")
        } else {
            File(context.filesDir, "performance_log.txt")
        }
    }

    /**
     * Appends a performance timing entry to the performance log.
     * Use this to trace slow operations such as workspace/PDF loading.
     */
    fun logPerformance(context: Context, tag: String, message: String) {
        val logFile = performanceLogFile(context)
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
