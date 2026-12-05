// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.Manifest.permission.CAMERA
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.text.InputType
import android.text.format.DateFormat
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.MimeTypeMap
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.shell.R
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PromptDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate.AuthPrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.BasePrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.ColorPrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.DateTimePrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.FilePrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptResponse
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.temporal.WeekFields
import java.util.Locale

internal class BrowserPrompts(private val activity: Activity, private val owner: OwnerInteraction) : PromptDelegate {
    private val captureFiles = mutableListOf<File>()
    private val selectedFiles = mutableListOf<Uri>()

    override fun onAuthPrompt(session: GeckoSession, prompt: AuthPrompt): GeckoResult<PromptResponse> {
        val options = prompt.authOptions
        val origin = browserOrigin(options.uri)
        if (origin == null || options.flags and AuthPrompt.AuthOptions.Flags.CROSS_ORIGIN_SUB_RESOURCE != 0) {
            return GeckoResult.fromValue(prompt.dismiss())
        }
        return present(prompt) { request, result ->
            val passwordOnly = options.flags and AuthPrompt.AuthOptions.Flags.ONLY_PASSWORD != 0
            val user = field(R.string.browser_username, InputType.TYPE_TEXT_VARIATION_URI)
            val password = field(R.string.browser_password, InputType.TYPE_TEXT_VARIATION_PASSWORD)
            val layout = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                if (!passwordOnly) addView(user)
                addView(password)
            }
            val dialog = AlertDialog.Builder(activity)
                .setTitle(R.string.browser_auth)
                .setMessage(origin)
                .setView(layout)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.browser_sign_in) { _, _ ->
                    request.finish {
                        val response = if (passwordOnly) prompt.confirm(password.text.toString())
                        else prompt.confirm(user.text.toString(), password.text.toString())
                        password.text.clear()
                        user.text.clear()
                        result.complete(response)
                    }
                }.create()
            dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            request.show(dialog)
        }
    }

    override fun onColorPrompt(session: GeckoSession, prompt: ColorPrompt): GeckoResult<PromptResponse> =
        present(prompt) { request, result ->
            val color = field(R.string.browser_color_hex, InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS).apply {
                setText(prompt.defaultValue?.takeIf(hexColor::matches) ?: "#000000")
            }
            val palette = (prompt.predefinedValues.orEmpty().toList() + standardColors)
                .filter(hexColor::matches).distinct().take(12)
            val dialog = AlertDialog.Builder(activity)
                .setTitle(R.string.browser_color)
                .setItems(palette.toTypedArray()) { _, which ->
                    request.finish { result.complete(prompt.confirm(palette[which].lowercase(Locale.ROOT))) }
                }
                .setView(color)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, null)
                .create()
            request.show(dialog)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                val value = color.text.toString().trim()
                if (hexColor.matches(value)) {
                    request.finish { result.complete(prompt.confirm(value.lowercase(Locale.ROOT))) }
                } else {
                    color.error = activity.getString(R.string.browser_color_invalid)
                }
            }
        }

    override fun onDateTimePrompt(session: GeckoSession, prompt: DateTimePrompt): GeckoResult<PromptResponse> =
        present(prompt) { request, result ->
            val value = prompt.defaultValue.orEmpty()
            fun confirm(chosen: String) {
                request.finish { result.complete(prompt.confirm(chosen)) }
            }
            fun time(datePrefix: String) {
                val initial = parseTime(value.substringAfter('T')) ?: LocalTime.now().withSecond(0).withNano(0)
                val precision = pickerTimePrecision(prompt.stepValue, initial,
                    parseTime(prompt.minValue.orEmpty().substringAfter('T')),
                    parseTime(prompt.maxValue.orEmpty().substringAfter('T')))
                request.show(TimePickerDialog(activity, { _, hour, minute ->
                    val chosen = initial.withHour(hour).withMinute(minute)
                    if (precision == PickerTimePrecision.MINUTES) confirm(datePrefix + precision.format(chosen))
                    else chooseSubMinute(request, chosen, precision) { confirm(datePrefix + it) }
                }, initial.hour, initial.minute, DateFormat.is24HourFormat(activity)).apply {
                    setTitle(R.string.browser_time)
                })
            }

            if (prompt.type == DateTimePrompt.Type.TIME) {
                time("")
            } else {
                val minimum = pickerDate(prompt.minValue.orEmpty(), prompt.type)
                val maximum = pickerDate(prompt.maxValue.orEmpty(), prompt.type)?.takeIf { minimum == null || it >= minimum }
                var initial = pickerDate(value, prompt.type) ?: LocalDate.now()
                if (minimum != null && initial < minimum) initial = minimum
                if (maximum != null && initial > maximum) initial = maximum
                request.show(DatePickerDialog(activity, { _, year, month, day ->
                    val date = LocalDate.of(year, month + 1, day)
                    when (prompt.type) {
                        DateTimePrompt.Type.DATETIME_LOCAL -> time("${date}T")
                        DateTimePrompt.Type.MONTH -> confirm(date.format(yearMonth))
                        DateTimePrompt.Type.WEEK -> confirm(isoWeek(date))
                        else -> confirm(date.toString())
                    }
                }, initial.year, initial.monthValue - 1, initial.dayOfMonth).apply {
                    setTitle(R.string.browser_date)
                    val zone = ZoneId.systemDefault()
                    minimum?.let { datePicker.minDate = it.atStartOfDay(zone).toInstant().toEpochMilli() }
                    val lastDay = if (prompt.type == DateTimePrompt.Type.MONTH) {
                        maximum?.let { it.withDayOfMonth(it.lengthOfMonth()) }
                    } else if (prompt.type == DateTimePrompt.Type.WEEK) maximum?.plusDays(6) else maximum
                    lastDay?.let { datePicker.maxDate = it.atStartOfDay(zone).toInstant().toEpochMilli() }
                })
            }
        }

    override fun onFilePrompt(session: GeckoSession, prompt: FilePrompt): GeckoResult<PromptResponse> {
        if (prompt.type == FilePrompt.Type.FOLDER) return GeckoResult.fromValue(prompt.dismiss())
        return present(prompt) { request, result ->
            val mimeTypes = prompt.mimeTypes.orEmpty().mapNotNull(::pickerMime).distinct()
            fun documents() {
                request.hide()
                val choose = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).apply {
                    type = mimeTypes.singleOrNull() ?: "*/*"
                    if (mimeTypes.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes.toTypedArray())
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, prompt.type == FilePrompt.Type.MULTIPLE)
                }
                BrowserSystemActivity.pick(activity, choose) { accepted, files ->
                    val selected = if (prompt.type == FilePrompt.Type.MULTIPLE) files else files.take(1)
                    (files - selected.toSet()).forEach(BrowserSystemActivity::removeUpload)
                    if (request.pending && accepted && selected.isNotEmpty()) {
                        request.finish {
                            try {
                                val response = prompt.confirm(activity.applicationContext, selected.toTypedArray())
                                selectedFiles.addAll(selected)
                                result.complete(response)
                            } catch (_: SecurityException) {
                                selected.forEach(BrowserSystemActivity::removeUpload)
                                result.complete(if (prompt.isComplete) null else prompt.dismiss())
                            }
                        }
                    } else {
                        selected.forEach(BrowserSystemActivity::removeUpload)
                        request.cancel()
                    }
                }
            }
            if (prompt.type == FilePrompt.Type.SINGLE && mimeTypes.any { it.startsWith("image/") }) {
                request.show(AlertDialog.Builder(activity)
                    .setTitle(R.string.browser_choose_image)
                    .setItems(arrayOf(activity.getString(R.string.browser_choose_files), activity.getString(R.string.browser_take_photo))) { _, choice ->
                        if (choice == 0) documents() else takePhoto(request, prompt, result)
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .create())
            } else documents()
        }
    }

    private fun chooseSubMinute(
        request: OwnerInteraction.Request,
        chosen: LocalTime,
        precision: PickerTimePrecision,
        confirm: (String) -> Unit,
    ) {
        val seconds = timeField(R.string.browser_seconds, chosen.second)
        val millis = if (precision == PickerTimePrecision.MILLIS) timeField(R.string.browser_milliseconds, chosen.nano / 1_000_000) else null
        val fields = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(timeLabel(R.string.browser_seconds, seconds))
            addView(seconds)
            if (millis != null) {
                addView(timeLabel(R.string.browser_milliseconds, millis))
                addView(millis)
            }
        }
        val dialog = AlertDialog.Builder(activity).setTitle(R.string.browser_time).setView(fields)
            .setNegativeButton(android.R.string.cancel, null).setPositiveButton(android.R.string.ok, null).create()
        request.show(dialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            val second = seconds.text.toString().toIntOrNull()?.takeIf { it in 0..59 }
            val subSecond = if (millis == null) 0 else millis.text.toString().toIntOrNull()?.takeIf { it in 0..999 }
            when {
                second == null -> seconds.error = activity.getString(R.string.browser_seconds_invalid)
                subSecond == null -> millis?.error = activity.getString(R.string.browser_milliseconds_invalid)
                else -> confirm(precision.format(chosen.withSecond(second).withNano(subSecond * 1_000_000)))
            }
        }
    }

    private fun timeField(label: Int, value: Int) = EditText(activity).apply {
        id = View.generateViewId()
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_NUMBER
        setHint(label)
        setText(value.toString())
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }

    private fun timeLabel(label: Int, field: EditText) = TextView(activity).apply {
        setText(label)
        labelFor = field.id
    }

    private fun takePhoto(request: OwnerInteraction.Request, prompt: FilePrompt, result: GeckoResult<PromptResponse>) {
        request.hide()
        BrowserSystemActivity.permit(activity, arrayOf(CAMERA)) permission@{ granted ->
            if (!request.pending) return@permission
            if (!granted) {
                request.cancel()
                return@permission
            }
            val file = try {
                CameraCaptureProvider.create(activity)
            } catch (_: IOException) {
                request.cancel()
                return@permission
            }
            val uri = CameraCaptureProvider.uri(activity, file)
            val grant = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            val camera = Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, uri)
                .addFlags(grant).apply {
                    clipData = ClipData.newRawUri("Photo", uri)
                    if (prompt.capture == FilePrompt.Capture.USER) putExtra("android.intent.extras.CAMERA_FACING", 1)
                }
            BrowserSystemActivity.pick(activity, camera) { accepted, _ ->
                activity.revokeUriPermission(uri, grant)
                if (request.pending && accepted && file.length() > 0) {
                    captureFiles.add(file)
                    request.finish { result.complete(prompt.confirm(activity.applicationContext, Uri.fromFile(file))) }
                } else {
                    file.delete()
                    request.cancel()
                }
            }
        }
    }

    private fun present(prompt: BasePrompt, show: (OwnerInteraction.Request, GeckoResult<PromptResponse>) -> Unit): GeckoResult<PromptResponse> {
        val result = GeckoResult<PromptResponse>()
        val request = owner.begin { result.complete(if (prompt.isComplete) null else prompt.dismiss()) } ?: return result
        prompt.delegate = object : PromptDelegate.PromptInstanceDelegate {
            override fun onPromptDismiss(prompt: BasePrompt) = request.cancel()
        }
        show(request, result)
        return result
    }

    private fun field(hint: Int, variation: Int) = EditText(activity).apply {
        setHint(hint)
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or variation
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        isSaveEnabled = false
    }

    fun clearCaptures() {
        captureFiles.forEach(File::delete)
        captureFiles.clear()
        selectedFiles.forEach(BrowserSystemActivity::removeUpload)
        selectedFiles.clear()
    }

    private companion object {
        val hexColor = Regex("#[0-9a-fA-F]{6}")
        val standardColors = listOf("#000000", "#ffffff", "#e53935", "#ffb300", "#43a047", "#1e88e5", "#8e24aa")
        val yearMonth: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM", Locale.ROOT)
    }
}

internal enum class PickerTimePrecision(pattern: String) {
    MINUTES("HH:mm"), SECONDS("HH:mm:ss"), MILLIS("HH:mm:ss.SSS");

    private val formatter = DateTimeFormatter.ofPattern(pattern, Locale.ROOT)
    fun format(time: LocalTime): String = time.format(formatter)
}

internal fun pickerTimePrecision(step: String?, vararg values: LocalTime?): PickerTimePrecision {
    val size = step?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: 60.0
    return when {
        step == "any" || size % 1.0 != 0.0 || values.any { it != null && it.nano != 0 } -> PickerTimePrecision.MILLIS
        size % 60.0 != 0.0 || values.any { it != null && it.second != 0 } -> PickerTimePrecision.SECONDS
        else -> PickerTimePrecision.MINUTES
    }
}

private fun pickerMime(raw: String): String? {
    val value = raw.trim().lowercase(Locale.ROOT)
    if (value.startsWith('.')) return MimeTypeMap.getSingleton().getMimeTypeFromExtension(value.drop(1))
    return value.takeIf { it.matches(Regex("[a-z0-9+.*-]+/[a-z0-9+.*-]+")) }
}

private fun parseTime(value: String) = try { LocalTime.parse(value) } catch (_: DateTimeParseException) { null }

private fun pickerDate(value: String, type: Int): LocalDate? = try {
    when (type) {
        DateTimePrompt.Type.MONTH -> LocalDate.parse("$value-01")
        DateTimePrompt.Type.WEEK -> LocalDate.parse("$value-1", DateTimeFormatter.ISO_WEEK_DATE)
        else -> LocalDate.parse(value.substringBefore('T'))
    }.takeIf { it.year in 1..9999 }
} catch (_: DateTimeParseException) {
    null
}

private fun isoWeek(date: LocalDate) = String.format(
    Locale.ROOT, "%04d-W%02d", date.get(WeekFields.ISO.weekBasedYear()), date.get(WeekFields.ISO.weekOfWeekBasedYear()),
)
