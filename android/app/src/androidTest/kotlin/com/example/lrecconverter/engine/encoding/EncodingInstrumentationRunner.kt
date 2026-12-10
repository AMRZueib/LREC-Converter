package com.example.lrecconverter.engine.encoding

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import java.io.PrintWriter
import java.io.StringWriter
import java.security.MessageDigest

/**
 * Dependency-light [android.app.Instrumentation] runner for Batch 03 encoding verification.
 *
 * Requires no AndroidX or JUnit dependencies while emitting standard instrumentation status
 * events compatible with `am instrument` and Gradle's InstrumentationResultParser, plus a
 * SHA-256 integrity digest of the test run summary.
 */
class EncodingInstrumentationRunner : Instrumentation() {

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        super.onStart()

        val suite = EncodingInstrumentationTestSuite(targetContext.cacheDir)
        val tests = suite.allTests() + EncodingInstrumentationTestSuite.TestCase(
            "testRoomReopenAndCommitRecovery",
            { verifyRoomReopen(targetContext) },
        )
        val total = tests.size

        var passed = 0
        var failed = 0
        val reportLines = mutableListOf<String>()

        tests.forEachIndexed { idx, testCase ->
            val current = idx + 1
            val startBundle = createStatusBundle(testCase.name, current, total)
            sendStatus(STATUS_START, startBundle)

            try {
                val detail = testCase.block()
                passed++
                val line = "PASS ${testCase.name}: $detail"
                reportLines.add(line)

                val okBundle = createStatusBundle(testCase.name, current, total).apply {
                    putString("detail", detail)
                }
                sendStatus(STATUS_OK, okBundle)
            } catch (t: Throwable) {
                failed++
                val sw = StringWriter()
                t.printStackTrace(PrintWriter(sw))
                val stack = sw.toString()
                reportLines.add("FAIL ${testCase.name}: ${t.message}")

                val failBundle = createStatusBundle(testCase.name, current, total).apply {
                    putString("stack", stack)
                }
                sendStatus(STATUS_FAILURE, failBundle)
            }
        }

        val canonicalReport = buildString {
            appendLine("LREC_B03_ENCODING_RESULT total=$total passed=$passed failed=$failed")
            reportLines.forEach { appendLine(it) }
        }
        val sha256 = sha256Hex(canonicalReport)
        val signedSummary = buildString {
            append(canonicalReport)
            appendLine("LREC_B03_SHA256=$sha256")
        }

        val results = Bundle().apply {
            putString(REPORT_KEY_IDENTIFIER, RUNNER_ID)
            putString(REPORT_KEY_STREAMRESULT, "\n$signedSummary")
            putInt("lrec_b03_total", total)
            putInt("lrec_b03_passed", passed)
            putInt("lrec_b03_failed", failed)
            putString("lrec_b03_sha256", sha256)
            putString("lrec_b03_summary", canonicalReport)
        }

        val resultCode = if (failed == 0) Activity.RESULT_OK else Activity.RESULT_CANCELED
        finish(resultCode, results)
    }

    private fun createStatusBundle(testName: String, current: Int, total: Int): Bundle =
        Bundle().apply {
            putString(REPORT_KEY_IDENTIFIER, RUNNER_ID)
            putString("class", SUITE_CLASS_NAME)
            putString("test", testName)
            putInt("current", current)
            putInt("numtests", total)
        }

    private fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private companion object {
        private const val RUNNER_ID = "EncodingInstrumentationRunner"
        private const val SUITE_CLASS_NAME =
            "com.example.lrecconverter.engine.encoding.EncodingInstrumentationTestSuite"
        private const val STATUS_START = 1
        private const val STATUS_OK = 0
        private const val STATUS_FAILURE = -2
    }
}
