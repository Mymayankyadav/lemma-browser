// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import android.app.Activity
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.R
import org.lemma.browser.shell.ask.companionEntry

/** In the Personal window. A second dialog window would take focus away from the selected app. */
fun mountLineResearch(activity: Activity, place: FrameLayout, host: LineResearchHost): AutoCloseable {
    require(host.current())
    return LineResearchPanel(activity, host).also { it.mount(place) }
}

internal class LineResearchPanel(val activity: Activity, private val host: LineResearchHost) : AutoCloseable {
    private var closed = false
    private var run: LineResearchRun? = null
    private var releaseBack: AutoCloseable? = null
    private var reportTimer: Runnable? = null
    private var extra: View? = null
    private val frame = object : FrameLayout(activity) {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) back()
            return true
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            finish(remove = false)
        }
    }.apply {
        setBackgroundColor(LineFill.ground.of(context))
        isClickable = true
        isFocusableInTouchMode = true
        isSaveEnabled = false
        filterTouchesWhenObscured = true
        if (Build.VERSION.SDK_INT >= 30) {
            setOnApplyWindowInsetsListener { _, insets ->
                val area = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                setPadding(area.left, area.top, area.right, area.bottom)
                insets
            }
        }
    }
    val appName get() = host.appName.takeIf { host.joined() }
    private var connected = host.joined()
    private val content = column()
    private var progress: LineResearchProgress? = null
    private val validity = object : Runnable {
        override fun run() {
            if (closed) return
            if (!host.current()) return close()
            val now = host.joined()
            if (connected != now) {
                connected = now
                dismiss()
                if (run == null) {
                    content.removeAllViews()
                    LineResearchSetup(this@LineResearchPanel).show(content)
                } else progress?.refresh()
            }
            progress?.updateMinutes()
            frame.postDelayed(this, 500)
        }
    }

    fun mount(place: FrameLayout) {
        frame.addView(content, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        place.addView(frame, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        frame.requestApplyInsets()
        frame.requestFocus()
        if (Build.VERSION.SDK_INT >= 33) {
            val dispatcher = activity.onBackInvokedDispatcher
            val callback = android.window.OnBackInvokedCallback { back() }
            dispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
            releaseBack = AutoCloseable { dispatcher.unregisterOnBackInvokedCallback(callback) }
        }
        LineResearchSetup(this).show(content)
        frame.post(validity)
    }

    fun start(request: ResearchRequest): Boolean {
        if (closed || run != null || !host.current()) return false
        val next = LineResearchRun(host, request) { progress?.refresh() }
        if (!next.start()) return false
        run = next
        hideKeyboard()
        content.removeAllViews()
        progress = LineResearchProgress(this, next, content).also { it.refresh() }
        return true
    }

    fun afterReportWait(millis: Long, elapsed: () -> Unit) {
        reportTimer?.let { frame.removeCallbacks(it) }
        if (closed) return
        val task = Runnable {
            reportTimer = null
            elapsed()
        }
        reportTimer = task
        frame.postDelayed(task, millis)
    }

    fun chooser(): View? {
        val place = frame.parent as? FrameLayout ?: return null
        fun choice() = place.findViewById<View>(R.id.browser_ask)?.companionEntry?.choose
        val action = choice() ?: return null
        return button(R.string.line_research_choose) {
            if (!closed && host.current() && !host.joined() && action === choice()) {
                hideKeyboard()
                if (run == null) close()
                action()
            }
        }
    }

    fun back() {
        when {
            extra != null -> dismiss()
            run?.finished == false -> progress?.actions(leaving = true)
            else -> close()
        }
    }

    fun text(id: Int, vararg args: Any): String = activity.getString(id, *args)
    fun dp(size: Int) = activity.lineDp(size)
    fun full(top: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) }
    fun weight() = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
    fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    fun row() = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
    fun scroll(content: View) = ScrollView(activity).apply {
        isFillViewport = true
        addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
    }
    fun rule() = View(activity).apply {
        setBackgroundColor(LineEdge.line.of(context))
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(1))
    }
    fun button(id: Int, style: LineButtons.Style = LineButtons.Style.MAIN, action: () -> Unit) =
        LineButtons.button(activity, text(id), style, action)
    fun heading(title: Int, close: () -> Unit) = row().apply {
        addView(activity.lineIconButton(text(R.string.research_close), Signs.drawable.line_icon_close, onTap = close))
        addView(activity.lineWords(text(title), LineTypes.sheet), weight())
    }

    /** A short choice sheet stays in the same focus/owner scope as its opener. */
    fun sheet(title: Int, build: LinearLayout.() -> Unit) {
        dismiss()
        val options = column().apply {
            setPadding(dp(20), dp(12), dp(20), dp(20))
            background = activity.lineShape(LineFill.sheet, 24)
            isClickable = true
            addView(heading(title, ::dismiss), full())
            build()
        }
        val cover = FrameLayout(activity).apply {
            setBackgroundColor(LineFill.handle.of(context) and 0x00ffffff or 0x66000000)
            setOnClickListener { dismiss() }
            addView(ScrollView(activity).apply { addView(options) },
                FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        }
        extra = cover
        content.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        frame.addView(cover, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    fun dismiss() {
        extra?.let {
            hideKeyboard()
            frame.removeView(it)
            content.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            extra = null
        }
    }

    private fun hideKeyboard() {
        activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(frame.windowToken, 0)
    }

    override fun close() = finish(remove = true)

    private fun finish(remove: Boolean) {
        if (closed) return
        closed = true
        run?.retire()
        releaseBack?.close()
        frame.removeCallbacks(validity)
        reportTimer?.let { frame.removeCallbacks(it) }
        reportTimer = null
        hideKeyboard()
        if (remove) (frame.parent as? FrameLayout)?.removeView(frame)
        host.close()
    }
}
