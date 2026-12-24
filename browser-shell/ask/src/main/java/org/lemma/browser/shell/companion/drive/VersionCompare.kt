// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.R
import kotlin.math.roundToInt

/** A display of two supplied local inputs. Saving uses only the thread's existing verified decision. */
internal object VersionCompare {
    fun show(page: TaskFilePage, pair: DriveVersionPair, save: (() -> Unit)?) {
        page.cleanup = pair::close
        val before = pair.before.text
        val after = pair.after.text
        if (before != null && after != null) {
            page.prepare({ compareLines(before, after) }) { lines ->
                page.body.removeAllViews()
                page.body.addView(text(page.context, pair, lines, save))
            }
        } else {
            pdf(page, pair, 0, save)
        }
    }

    private fun sideBySide(c: Context, left: View, right: View) = LinearLayout(c).apply {
        addView(left, LinearLayout.LayoutParams(0, -2, 1f))
        addView(right, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = c.lineDp(10) })
    }

    private fun title(c: Context, file: DriveFileVersion) =
        c.getString(R.string.line_task_files_version, file.name, file.version)

    private fun headings(c: Context, pair: DriveVersionPair) = sideBySide(c,
        c.lineWords(title(c, pair.before), LineTypes.section), c.lineWords(title(c, pair.after), LineTypes.section))

    private fun LinearLayout.options(pair: DriveVersionPair, save: (() -> Unit)?) {
        if (save == null) return
        addView(context.lineWords(context.getString(R.string.line_task_files_keep, pair.before.version),
            LineTypes.second, LineWords.quiet))
        addView(LineButtons.button(context, context.getString(R.string.line_task_files_save, pair.after.version),
            onTap = save))
    }

    private fun LinearLayout.pages(index: Int, total: Int, move: (Int) -> Unit) {
        if (total <= 1) return
        fun button(label: Int, target: Int) = LineButtons.button(context, context.getText(label),
            LineButtons.Style.SECOND) { move(target) }
        val prior = if (index > 0) button(R.string.line_task_files_before, index - 1) else null
        val next = if (index + 1 < total) button(R.string.line_task_files_after, index + 1) else null
        addView(if (prior == null) checkNotNull(next) else LineButtons.pair(context, prior, next))
    }

    fun text(c: Context, pair: DriveVersionPair, lines: List<ComparedLine>, save: (() -> Unit)?) =
        LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            val length = 50
            fun draw(index: Int) {
                removeAllViews()
                val start = index * length
                val end = minOf(lines.size, start + length)
                if (lines.size > length) addView(c.lineWords(c.getString(R.string.line_task_files_lines,
                    start + 1, end), LineTypes.second, LineWords.quiet))
                addView(headings(c, pair))
                for ((before, after) in lines.subList(start, end)) {
                    fun words(value: String?, added: Boolean): View {
                        if (value == null || before == after) return c.lineWords(value.orEmpty(), LineTypes.read)
                        return c.lineWords((if (added) "+ " else "− ") + value, LineTypes.read,
                            if (added) LineWords.seaWords else LineWords.alarmWords).apply {
                            background = c.lineShape(if (added) LineFill.seaPale else LineFill.brickPale, 8)
                        }
                    }
                    addView(sideBySide(c, words(before, false), words(after, true)))
                }
                pages(index, (lines.size + length - 1) / length, ::draw)
                options(pair, save)
                if (isAttachedToWindow) post { getChildAt(0)?.requestRectangleOnScreen(android.graphics.Rect(0, 0, width, 1)) }
            }
            draw(0)
        }

    private class Preview(val count: Int, val bitmap: Bitmap?) {
        fun release() { bitmap?.recycle() }
    }

    fun sourcePage(source: ParcelFileDescriptor, page: Int): Bitmap {
        require(page > 0)
        return checkNotNull(render(source, page - 1).bitmap)
    }

    private fun render(source: ParcelFileDescriptor, index: Int): Preview {
        val fd = source.fileDescriptor
        require(Os.fcntlInt(fd, OsConstants.F_GETFL, 0) and OsConstants.O_ACCMODE == OsConstants.O_RDONLY)
        Os.lseek(fd, 0, OsConstants.SEEK_SET)
        val copy = source.dup()
        val pdf = try { PdfRenderer(copy) } catch (e: Exception) { copy.close(); throw e }
        return pdf.use {
            val count = pdf.pageCount
            require(count > 0)
            if (index >= count) return@use Preview(count, null)
            pdf.openPage(index).use { page ->
                val scale = minOf(768f / page.width, 1024f / page.height)
                val image = Bitmap.createBitmap((page.width * scale).roundToInt().coerceAtLeast(1),
                    (page.height * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                image.eraseColor(Color.WHITE)
                page.render(image, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                Preview(count, image)
            }
        }
    }

    private fun pdf(page: TaskFilePage, pair: DriveVersionPair, index: Int, save: (() -> Unit)?) {
        if (!page.current()) return
        val c = page.context
        page.body.removeAllViews()
        page.body.addView(LineStates.waiting(c, c.getString(R.string.line_task_files_opening)))
        page.prepare({
            val left = render(checkNotNull(pair.before.pdf), index)
            try { left to render(checkNotNull(pair.after.pdf), index) }
            catch (e: Exception) { left.release(); throw e }
        }, { (left, right) -> left.release(); right.release() }) { (left, right) ->
            fun column(file: DriveFileVersion, image: Preview) = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                val label = title(c, file)
                addView(c.lineWords(label, LineTypes.section))
                if (image.bitmap != null) {
                    val number = c.getString(R.string.line_task_files_page, index + 1, image.count)
                    addView(c.lineWords(number, LineTypes.second, LineWords.quiet))
                    addView(ImageView(c).apply {
                        adjustViewBounds = true
                        contentDescription = "$label, $number"
                        setImageBitmap(image.bitmap)
                    }, LinearLayout.LayoutParams(-1, -2))
                }
            }
            page.body.apply {
                removeAllViews()
                addView(sideBySide(c, column(pair.before, left), column(pair.after, right)))
                pages(index, maxOf(left.count, right.count)) { pdf(page, pair, it, save) }
                options(pair, save)
            }
        }
    }
}
