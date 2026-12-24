package com.zenread.reader.engine

import android.app.Activity
import android.app.Instrumentation
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewCompat
import kotlin.concurrent.thread
import org.junit.runner.Description
import org.junit.runner.JUnitCore
import org.junit.runner.Request
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener

/**
 * Runs [ReaderLegacyEntryTest] from the home screen, for a phone that cannot be reached with adb.
 * Same test class as `am instrument`; only the instrumentation is a stand-in that supplies contexts.
 */
class DeviceTestActivity : Activity() {
    private enum class Outcome(val label: String) {
        WAITING("等待"), RUNNING("进行中…"), PASSED("通过"), FAILED("失败"), SKIPPED("未验证"),
    }

    private class Case(val method: String, val title: String) {
        var outcome = Outcome.WAITING
        var detail: String? = null
        var millis = 0L
    }

    private val cases = listOf(
        Case("coldReaderUrlRendersBody", "直接打开书"),
        Case("standbyReadyThenOpenRendersBody", "预热完成后打开书"),
        Case("standbyOpenBeforeReadyRendersBody", "预热没完成就打开书"),
    )
    private var runError: String? = null
    private lateinit var summary: TextView
    private lateinit var report: TextView
    private lateinit var again: Button
    private lateinit var copy: Button
    private lateinit var share: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val space = (20 * resources.displayMetrics.density).toInt()
        summary = TextView(this).apply {
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
        }
        report = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.BLACK)
            setTextIsSelectable(true)
            setPadding(0, space, 0, space)
        }
        again = Button(this).apply { text = "重新测试"; setOnClickListener { runTests() } }
        copy = Button(this).apply {
            text = "复制结果"
            setOnClickListener {
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Zen Read 测试结果", reportText()))
                Toast.makeText(this@DeviceTestActivity, "已复制", Toast.LENGTH_SHORT).show()
            }
        }
        share = Button(this).apply {
            text = "分享结果"
            setOnClickListener {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, reportText())
                startActivity(Intent.createChooser(send, null))
            }
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(space, space, space, space)
            listOf(summary, report, copy, share, again).forEach(::addView)
        }
        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            setBackgroundColor(Color.WHITE)
            addView(column)
        })
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        runTests()
    }

    private fun runTests() {
        runError = null
        cases.forEach { it.outcome = Outcome.WAITING; it.detail = null; it.millis = 0 }
        setFinished(false)
        val app = applicationContext
        thread(name = "device-tests") {
            val error = try {
                InstrumentationRegistry.registerInstance(LocalInstrumentation(app), Bundle())
                val result = JUnitCore().apply { addListener(Listener()) }
                    .run(Request.aClass(ReaderLegacyEntryTest::class.java))
                // Failures outside a known case (e.g. class setup) must not disappear.
                result.failures.filter { failure -> cases.none { it.method == failure.description.methodName } }
                    .joinToString("\n") { it.trace.take(MAX_DETAIL) }.ifEmpty { null }
            } catch (error: Throwable) {
                error.stackTraceToString().take(MAX_DETAIL)
            }
            runOnUiThread {
                runError = error
                setFinished(true)
            }
        }
    }

    private inner class Listener : RunListener() {
        private var started = 0L

        override fun testStarted(description: Description) {
            started = System.nanoTime()
            update(description) { it.outcome = Outcome.RUNNING }
        }

        override fun testFailure(failure: Failure) = update(failure.description) {
            it.outcome = Outcome.FAILED
            it.detail = failure.trace.take(MAX_DETAIL)
        }

        override fun testAssumptionFailure(failure: Failure) = update(failure.description) {
            it.outcome = Outcome.SKIPPED
            it.detail = failure.message
        }

        override fun testFinished(description: Description) {
            val elapsed = (System.nanoTime() - started) / 1_000_000
            update(description) {
                it.millis = elapsed
                if (it.outcome == Outcome.RUNNING) it.outcome = Outcome.PASSED
            }
        }

        private fun update(description: Description, change: (Case) -> Unit) {
            runOnUiThread {
                cases.find { it.method == description.methodName }?.let(change)
                report.text = reportText()
            }
        }
    }

    private fun setFinished(finished: Boolean) {
        val passed = cases.count { it.outcome == Outcome.PASSED }
        val allPassed = passed == cases.size && runError == null
        summary.text = when {
            !finished -> "正在测试，请不要离开这个页面"
            allPassed -> "全部通过（$passed/${cases.size}）"
            else -> "没有全部通过（$passed/${cases.size}）"
        }
        summary.setTextColor(
            when {
                !finished -> Color.BLACK
                allPassed -> Color.rgb(0x1B, 0x6E, 0x3C)
                else -> Color.rgb(0xB0, 0x1E, 0x1E)
            },
        )
        listOf(again, copy, share).forEach { it.isEnabled = finished }
        report.text = reportText()
    }

    private fun reportText(): String = buildString {
        cases.forEachIndexed { index, case ->
            append("${index + 1}. ${case.title}：${case.outcome.label}")
            if (case.millis > 0) append("（${case.millis} 毫秒）")
            append('\n')
            case.detail?.let { append(it).append('\n') }
        }
        runError?.let { append("\n运行出错：\n").append(it).append('\n') }
        val provider = WebViewCompat.getCurrentWebViewPackage(this@DeviceTestActivity)
        append("\n手机：${Build.MANUFACTURER} ${Build.MODEL}\n")
        append("系统：Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）\n")
        append("WebView：${provider?.packageName ?: "未找到"} ${provider?.versionName.orEmpty()}")
    }

    private class LocalInstrumentation(private val app: Context) : Instrumentation() {
        override fun getContext(): Context = app
        override fun getTargetContext(): Context = app
    }

    private companion object {
        const val MAX_DETAIL = 3_000
    }
}
