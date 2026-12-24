// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import org.lemma.browser.shell.chrome.V12AlertBuilder
import org.lemma.browser.shell.chrome.v12DialogContext
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12DialogsOn
import org.lemma.browser.shell.chrome.v12Px
import org.lemma.browser.shell.chrome.v12RowBackground
import org.lemma.browser.shell.chrome.v12Text
import android.content.DialogInterface
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.Manifest.permission.CAMERA
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.text.InputType
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.MimeTypeMap
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.ScrollView
import android.widget.TextView
import android.widget.TimePicker
import org.lemma.browser.shell.R
import org.lemma.browser.shell.siteinfo.GeckoSiteInformation
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.mozilla.geckoview.AllowOrDeny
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
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.time.temporal.WeekFields
import java.util.Locale

internal class BrowserPrompts(private val activity: Activity, private val owner: OwnerInteraction) : PromptDelegate {
    private val captureFiles = mutableListOf<File>()
    private val selectedFiles = mutableListOf<Uri>()

    private var fileRequest: OwnerInteraction.Request? = null
    // Never retain a second copy. These references borrow the existing owner-selected upload lifetime.
    private val givenDocuments = mutableListOf<File>()
    internal fun singleGivenPdf(): File? = givenDocuments.singleOrNull()?.takeIf {
        it.extension.equals("pdf", true) && it.parentFile?.parentFile == File(activity.cacheDir, "lemma-uploads")
    }
    fun retireFile() {
        fileRequest?.cancel()
        givenDocuments.clear()
    }

    var fileLimit: ((reply: (Long?) -> Unit) -> Unit)? = null
    var currentSite: () -> String? = { null }

    override fun onAlertPrompt(session: GeckoSession, prompt: PromptDelegate.AlertPrompt): GeckoResult<PromptResponse>? {
        if (!BrowserChromePreferences(activity).lineLook) return null
        val host = currentSite() ?: return GeckoResult.fromValue(prompt.dismiss())
        val page = GeckoSiteInformation.forSession(session)?.messages ?: return GeckoResult.fromValue(prompt.dismiss())
        val canMute = page.begin() ?: return GeckoResult.fromValue(prompt.dismiss())
        return question(prompt, { !page.muted && GeckoSiteInformation.forSession(session)?.messages === page }) { request, result ->
            fun done() = result.complete(if (prompt.isComplete) null else prompt.dismiss())
            LineQuestions.sheet(activity, request, activity.getString(R.string.line_says, host),
                activity.getString(R.string.line_quote, prompt.message.orEmpty().take(2048)),
                android.R.string.ok, { done() }, if (canMute) R.string.line_no_more_messages else null,
                { page.mute(); done() })
        }
    }

    override fun onBeforeUnloadPrompt(session: GeckoSession,
        prompt: PromptDelegate.BeforeUnloadPrompt): GeckoResult<PromptResponse>? {
        if (!BrowserChromePreferences(activity).lineLook) return null
        return question(prompt) { request, result ->
            fun answer(decision: AllowOrDeny) {
                result.complete(if (prompt.isComplete) null else prompt.confirm(decision))
            }
            LineQuestions.sheet(activity, request, activity.getString(R.string.line_leave_question),
                activity.getString(R.string.line_leave_body), R.string.line_stay, { answer(AllowOrDeny.DENY) },
                R.string.line_leave, { answer(AllowOrDeny.ALLOW) })
        }
    }

    private fun question(prompt: BasePrompt, valid: () -> Boolean = { true },
        build: (OwnerInteraction.Request, GeckoResult<PromptResponse>) -> android.app.Dialog,
    ): GeckoResult<PromptResponse> {
        val result = GeckoResult<PromptResponse>()
        val origin = currentSite()
        var active: OwnerInteraction.Request? = null
        var retired = false
        prompt.delegate = object : PromptDelegate.PromptInstanceDelegate {
            override fun onPromptDismiss(prompt: BasePrompt) {
                retired = true
                active?.cancel()
            }
        }
        LineQuestions.ask(activity, owner, {
            result.complete(if (retired || prompt.isComplete) null else if (prompt is PromptDelegate.BeforeUnloadPrompt)
                prompt.confirm(AllowOrDeny.DENY) else prompt.dismiss())
        }) { request ->
            if (retired || prompt.isComplete || !valid() || origin != currentSite()) return@ask null
            active = request
            build(request, result)
        }
        return result
    }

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
                if (v12DialogsOn(activity)) {
                    setPaddingRelative(activity.v12Px(16), activity.v12Px(8), activity.v12Px(16), activity.v12Px(8))
                    addView(password, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT).apply { if (!passwordOnly) topMargin = activity.v12Px(8) })
                } else addView(password)
            }
            val dialog = V12AlertBuilder(activity)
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
            val choose = DialogInterface.OnClickListener { _, which ->
                request.finish { result.complete(prompt.confirm(palette[which].lowercase(Locale.ROOT))) }
            }
            val dialog = V12AlertBuilder(activity)
                .setTitle(R.string.browser_color)
                .apply {
                    if (v12DialogsOn(activity)) {
                        val tokens = V12Tokens.palette(activity)
                        setAdapter(object : ArrayAdapter<String>(v12DialogContext(activity), android.R.layout.simple_list_item_1, palette) {
                            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                                val value = getItem(position).orEmpty()
                                return (super.getView(position, convertView, parent) as TextView).apply {
                                    v12Text(tokens.text, 15f)
                                    minHeight = activity.v12Px(48)
                                    minimumHeight = activity.v12Px(48)
                                    gravity = Gravity.CENTER_VERTICAL
                                    background = v12RowBackground(tokens)
                                    setPaddingRelative(activity.v12Px(16), 0, activity.v12Px(16), 0)
                                    val swatch = GradientDrawable().apply {
                                        setColor(Color.parseColor(value))
                                        cornerRadius = activity.v12Px(8).toFloat()
                                        setStroke(activity.v12Px(1), tokens.border)
                                        setBounds(0, 0, activity.v12Px(28), activity.v12Px(28))
                                    }
                                    compoundDrawablePadding = activity.v12Px(12)
                                    setCompoundDrawablesRelative(swatch, null, null, null)
                                }
                            }
                        }, choose)
                    } else setItems(palette.toTypedArray(), choose)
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
            val value = prompt.defaultValue.orEmpty().replace(' ', 'T')
            fun confirm(chosen: String) {
                request.finish { result.complete(prompt.confirm(chosen)) }
            }
            fun time(date: LocalDate?) {
                val bounds = pickerTimeBounds(date, prompt.minValue, prompt.maxValue)
                val preferred = parseTime(value.substringAfter('T')) ?: LocalTime.now().withSecond(0).withNano(0)
                val initial = if (preferred in bounds) preferred else bounds.minimum ?: bounds.maximum ?: preferred
                val precision = pickerTimePrecision(prompt.stepValue, preferred,
                    parseTime(prompt.minValue.orEmpty().replace(' ', 'T').substringAfter('T')),
                    parseTime(prompt.maxValue.orEmpty().replace(' ', 'T').substringAfter('T')))
                val datePrefix = date?.let { "${it}T" }.orEmpty()
                showTime(request, initial, precision, bounds, { chosen ->
                    pickerTimeStepMatches(date, prompt.minValue, prompt.stepValue, chosen)
                }) { confirm(datePrefix + it) }
            }

            if (prompt.type == DateTimePrompt.Type.TIME) {
                time(null)
            } else {
                val minimum = pickerDate(prompt.minValue.orEmpty(), prompt.type)
                val maximum = pickerDate(prompt.maxValue.orEmpty(), prompt.type)?.takeIf { minimum == null || it >= minimum }
                val lastDay = when (prompt.type) {
                    DateTimePrompt.Type.MONTH -> maximum?.let { it.withDayOfMonth(it.lengthOfMonth()) }
                    DateTimePrompt.Type.WEEK -> maximum?.plusDays(6)
                    else -> maximum
                }
                val bounds = pickerDateBounds(minimum, lastDay)
                val initial = (pickerDate(value, prompt.type) ?: LocalDate.now()).coerceIn(bounds)
                val stepUnit = when (prompt.type) {
                    DateTimePrompt.Type.DATETIME_LOCAL -> null
                    DateTimePrompt.Type.MONTH -> ChronoUnit.MONTHS
                    DateTimePrompt.Type.WEEK -> ChronoUnit.WEEKS
                    else -> ChronoUnit.DAYS
                }
                showDate(request, initial, bounds, { date ->
                    stepUnit == null || pickerDateStepMatches(date, minimum, prompt.stepValue, stepUnit)
                }) { date ->
                    when (prompt.type) {
                        DateTimePrompt.Type.DATETIME_LOCAL -> time(date)
                        DateTimePrompt.Type.MONTH -> confirm(date.format(yearMonth))
                        DateTimePrompt.Type.WEEK -> confirm(isoWeek(date))
                        else -> confirm(date.toString())
                    }
                }
            }
        }

    override fun onFilePrompt(session: GeckoSession, prompt: FilePrompt): GeckoResult<PromptResponse> {
        if (prompt.type == FilePrompt.Type.FOLDER) return GeckoResult.fromValue(prompt.dismiss())
        return present(prompt) { request, result ->
            val mimeTypes = prompt.mimeTypes.orEmpty().mapNotNull(::pickerMime).distinct()
            val site = currentSite()
            if (site != null && prompt.type == FilePrompt.Type.SINGLE &&
                !session.settings.usePrivateMode && BrowserChromePreferences(activity).lineLook) {
                val kinds = prompt.mimeTypes.orEmpty().toList()
                fileRequest = request
                request.whenFinished = { if (fileRequest === request) fileRequest = null }
                LineFilePrompt(activity, session, site, request, kinds, mimeTypes,
                    live = { !prompt.isComplete && currentSite() == site },
                    camera = { receive -> takePhoto(request, prompt, result, receive) },
                    confirm = { uri ->
                        try {
                            val response = prompt.confirm(activity.applicationContext, uri)
                            val file = File(requireNotNull(uri.path))
                            if (file.parentFile?.name == "lemma-camera") captureFiles.add(file)
                            else {
                                selectedFiles.add(uri)
                                // Two confirmed documents are already ambiguous. A new document clears this scope.
                                if (givenDocuments.size < 2) givenDocuments.add(file)
                            }
                            result.complete(response)
                            true
                        } catch (_: SecurityException) {
                            result.complete(if (prompt.isComplete) null else prompt.dismiss())
                            false
                        }
                    },
                ).open(fileLimit)
                return@present
            }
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
                request.show(V12AlertBuilder(activity)
                    .setTitle(R.string.browser_choose_image)
                    .setItems(arrayOf(activity.getString(R.string.browser_choose_files), activity.getString(R.string.browser_take_photo))) { _, choice ->
                        if (choice == 0) documents() else takePhoto(request, prompt, result)
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .create())
            } else documents()
        }
    }

    private fun showDate(
        request: OwnerInteraction.Request,
        initial: LocalDate,
        bounds: ClosedRange<LocalDate>,
        matchesStep: (LocalDate) -> Boolean,
        confirm: (LocalDate) -> Unit,
    ) {
        // HTML dates use the ISO calendar across all locales and historical years.
        val first = bounds.start
        val last = bounds.endInclusive
        val firstMonth = YearMonth.from(first)
        val lastMonth = YearMonth.from(last)
        val year = dateNumber()
        val month = dateNumber()
        val day = dateNumber()

        fun updateMonths() {
            val from = if (year.value == first.year) first.monthValue else 1
            val to = if (year.value == last.year) last.monthValue else 12
            month.setDateRange(from..to)
        }
        fun updateDays() {
            val selectedMonth = YearMonth.of(year.value, month.value)
            val from = if (selectedMonth == firstMonth) first.dayOfMonth else 1
            val to = if (selectedMonth == lastMonth) last.dayOfMonth else selectedMonth.lengthOfMonth()
            day.setDateRange(from..to)
        }

        year.setDateRange(first.year..last.year)
        year.value = initial.year
        updateMonths()
        month.value = initial.monthValue
        updateDays()
        day.value = initial.dayOfMonth
        year.setOnValueChangedListener { _, _, _ ->
            updateMonths()
            updateDays()
        }
        month.setOnValueChangedListener { _, _, _ -> updateDays() }

        val fields = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            for ((label, field) in listOf(R.string.browser_year to year, R.string.browser_month to month, R.string.browser_day to day)) {
                addView(LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    addView(fieldLabel(label, field))
                    addView(field)
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
        }
        val stepError = TextView(activity).apply {
            setText(R.string.browser_date_off_step)
            if (v12DialogsOn(activity)) v12Text(V12Tokens.palette(activity).danger, 14f)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(stepError)
            addView(fields)
        }
        val dialog = V12AlertBuilder(activity)
            .setTitle(R.string.browser_date)
            .setView(content)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null)
            .create()
        request.show(dialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            fields.clearFocus()
            val date = LocalDate.of(year.value, month.value, day.value)
            if (matchesStep(date)) confirm(date) else stepError.visibility = View.VISIBLE
        }
    }

    private fun dateNumber() = NumberPicker(v12DialogContext(activity)).apply {
        id = View.generateViewId()
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    }

    private fun NumberPicker.setDateRange(range: IntRange) {
        if (range.first > maxValue) maxValue = range.last
        minValue = range.first
        maxValue = range.last
        wrapSelectorWheel = false
    }

    private fun showTime(
        request: OwnerInteraction.Request,
        initial: LocalTime,
        precision: PickerTimePrecision,
        bounds: PickerTimeBounds,
        matchesStep: (LocalTime) -> Boolean,
        confirm: (String) -> Unit,
    ) {
        val picker = TimePicker(v12DialogContext(activity)).apply {
            setIs24HourView(DateFormat.is24HourFormat(activity))
            hour = initial.hour
            minute = initial.minute
        }
        val seconds = if (precision == PickerTimePrecision.MINUTES) null else timeField(R.string.browser_seconds, initial.second)
        val millis = if (precision == PickerTimePrecision.MILLIS) timeField(R.string.browser_milliseconds, initial.nano / 1_000_000) else null
        val rangeError = TextView(activity).apply {
            if (v12DialogsOn(activity)) v12Text(V12Tokens.palette(activity).danger, 14f)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        val fields = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(picker)
            if (seconds != null) {
                addView(fieldLabel(R.string.browser_seconds, seconds))
                addView(seconds)
            }
            if (millis != null) {
                addView(fieldLabel(R.string.browser_milliseconds, millis))
                addView(millis)
            }
        }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(rangeError)
            addView(ScrollView(activity).apply { addView(fields) })
        }
        val dialog = V12AlertBuilder(activity).setTitle(R.string.browser_time)
            .setView(content)
            .setNegativeButton(android.R.string.cancel, null).setPositiveButton(android.R.string.ok, null).create()
        request.show(dialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            rangeError.visibility = View.GONE
            if (!picker.validateInput()) return@setOnClickListener
            picker.clearFocus()
            val second = if (seconds == null) 0 else seconds.text.toString().toIntOrNull()?.takeIf { it in 0..59 }
            val subSecond = if (millis == null) 0 else millis.text.toString().toIntOrNull()?.takeIf { it in 0..999 }
            when {
                second == null -> seconds?.error = activity.getString(R.string.browser_seconds_invalid)
                subSecond == null -> millis?.error = activity.getString(R.string.browser_milliseconds_invalid)
                else -> {
                    val chosen = LocalTime.of(picker.hour, picker.minute, second, subSecond * 1_000_000)
                    val error = when {
                        chosen !in bounds -> R.string.browser_time_out_of_range
                        !matchesStep(chosen) -> R.string.browser_time_off_step
                        else -> null
                    }
                    if (error == null) {
                        confirm(precision.format(chosen))
                    } else {
                        rangeError.setText(error)
                        rangeError.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    private fun timeField(label: Int, value: Int) = EditText(v12DialogContext(activity)).apply {
        id = View.generateViewId()
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_NUMBER
        setHint(label)
        setText(value.toString())
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }

    private fun fieldLabel(label: Int, field: View) = TextView(activity).apply {
        setText(label)
        labelFor = field.id
        if (v12DialogsOn(activity)) v12Text(V12Tokens.palette(activity).muted, 13f)
    }

    private fun takePhoto(
        request: OwnerInteraction.Request, prompt: FilePrompt, result: GeckoResult<PromptResponse>,
        receive: ((File) -> Unit)? = null,
    ) {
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
                    if (receive != null) {
                        receive(file)
                        return@pick
                    }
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

    private fun field(hint: Int, variation: Int) = EditText(v12DialogContext(activity)).apply {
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
        givenDocuments.clear()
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

internal fun pickerDateBounds(minimum: LocalDate?, maximum: LocalDate?): ClosedRange<LocalDate> {
    val first = minimum ?: LocalDate.of(1, 1, 1)
    val lastSupported = LocalDate.of(9999, 12, 31)
    return first..(maximum?.takeIf { it >= first }?.coerceAtMost(lastSupported) ?: lastSupported)
}

internal data class PickerTimeBounds(val minimum: LocalTime?, val maximum: LocalTime?, private val allowOvernight: Boolean) {
    operator fun contains(time: LocalTime): Boolean {
        if (allowOvernight && minimum != null && maximum != null && minimum > maximum) {
            return time >= minimum || time <= maximum
        }
        return (minimum == null || time >= minimum) && (maximum == null || time <= maximum)
    }
}

internal fun pickerTimeBounds(date: LocalDate?, minimum: String?, maximum: String?): PickerTimeBounds {
    fun limit(value: String?): LocalTime? {
        if (value == null) return null
        if (date == null) return parseTime(value)
        return parseDateTime(value)?.takeIf { it.toLocalDate() == date }?.toLocalTime()
    }
    return PickerTimeBounds(limit(minimum), limit(maximum), allowOvernight = date == null)
}

internal fun pickerTimeStepMatches(date: LocalDate?, minimum: String?, step: String?, time: LocalTime): Boolean {
    if (step == "any" || minimum == null) return true
    // GeckoView sends the live field value. Only a valid min identifies the HTML step base.
    val offsetMillis = if (date == null) {
        val anchor = parseTime(minimum) ?: return true
        (time.toNanoOfDay() - anchor.toNanoOfDay()) / 1_000_000
    } else {
        val anchor = parseDateTime(minimum) ?: return true
        val days = date.toEpochDay() - anchor.toLocalDate().toEpochDay()
        days * 86_400_000 + (time.toNanoOfDay() - anchor.toLocalTime().toNanoOfDay()) / 1_000_000
    }
    return pickerStepMatches(BigDecimal.valueOf(offsetMillis, 3), step, defaultStep = 60)
}

internal fun pickerDateStepMatches(date: LocalDate, minimum: LocalDate?, step: String?, unit: ChronoUnit): Boolean {
    if (minimum == null || step == "any") return true
    val offset = when (unit) {
        ChronoUnit.MONTHS -> unit.between(YearMonth.from(minimum), YearMonth.from(date))
        ChronoUnit.WEEKS -> unit.between(minimum, date.with(WeekFields.ISO.dayOfWeek(), 1))
        else -> ChronoUnit.DAYS.between(minimum, date)
    }
    return pickerStepMatches(BigDecimal.valueOf(offset), step, defaultStep = 1)
}

private fun pickerStepMatches(offset: BigDecimal, rawStep: String?, defaultStep: Long): Boolean {
    val step = rawStep?.takeIf { it.length <= 32 }?.toBigDecimalOrNull()
        ?.takeIf { it.signum() > 0 && it.scale() in -100..100 } ?: BigDecimal.valueOf(defaultStep)
    return offset.remainder(step).signum() == 0
}

private fun pickerMime(raw: String): String? {
    val value = raw.trim().lowercase(Locale.ROOT)
    if (value.startsWith('.')) return MimeTypeMap.getSingleton().getMimeTypeFromExtension(value.drop(1))
    return value.takeIf { it.matches(Regex("[a-z0-9+.*-]+/[a-z0-9+.*-]+")) }
}

private fun parseTime(value: String) = try { LocalTime.parse(value) } catch (_: DateTimeParseException) { null }

private fun parseDateTime(value: String) =
    try { LocalDateTime.parse(value.replace(' ', 'T')) } catch (_: DateTimeParseException) { null }

private fun pickerDate(value: String, type: Int): LocalDate? = try {
    when (type) {
        DateTimePrompt.Type.MONTH -> LocalDate.parse("$value-01")
        DateTimePrompt.Type.WEEK -> LocalDate.parse("$value-1", DateTimeFormatter.ISO_WEEK_DATE)
        else -> LocalDate.parse(value.substringBefore('T').substringBefore(' '))
    }.takeIf { it.year in 1..9999 }
} catch (_: DateTimeParseException) {
    null
}

private fun isoWeek(date: LocalDate) = String.format(
    Locale.ROOT, "%04d-W%02d", date.get(WeekFields.ISO.weekBasedYear()), date.get(WeekFields.ISO.weekOfWeekBasedYear()),
)
