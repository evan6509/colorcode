package dev.colorcode.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.ApplicationInfo
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.WindowInsets
import android.widget.*
import dev.colorcode.core.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var work: RetainedWork<MainActivity>
    private val actions = mutableListOf<Button>()
    private lateinit var text: EditText
    private lateinit var size: Spinner
    private lateinit var colors: Spinner
    private lateinit var colorNote: TextView
    private lateinit var source: TextView
    private lateinit var counter: TextView
    private lateinit var status: TextView
    private lateinit var preview: ImageView
    private lateinit var result: TextView
    private lateinit var maker: LinearLayout
    private lateinit var reader: LinearLayout
    private lateinit var savePng: Button
    private lateinit var sharePng: Button
    private lateinit var saveData: Button
    private lateinit var retryPhoto: Button
    private var retryCapture: String? = null
    private var fileBytes: ByteArray? = null
    private var fileName = "Binary file"
    private var madeCode: LastCodeStore.Code? = null
    private var pngBitmap: Bitmap? = null
    private var decoded: ByteArray? = null
    private var correctedBytes = 0
    private var decodedFormat = ColorCode.FORMAT_VERSION
    private var checkingUpdate = false
    private var page = MAKE
    private val tabs = mutableListOf<Button>()
    private lateinit var scroll: ScrollView
    private lateinit var output: LinearLayout
    private lateinit var details: TextView
    private lateinit var create: Button
    private lateinit var useText: Button
    private val navy = Color.rgb(32, 60, 128)
    private val teal = Color.rgb(0, 111, 99)
    private val tint = Color.rgb(227, 234, 246)
    private val ink = Color.rgb(25, 42, 61)
    private val muted = Color.rgb(82, 98, 113)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        @Suppress("UNCHECKED_CAST", "DEPRECATION")
        val retained = lastNonConfigurationInstance as? RetainedWork<MainActivity>
        work = retained ?: run {
            val executor = Executors.newSingleThreadExecutor()
            val main = Handler(Looper.getMainLooper())
            RetainedWork<MainActivity>({ executor.execute(it) }, { main.post(it) }, { message -> setWorkStatus(message) }, { executor.shutdown() })
        }
        val root = column().apply { isFocusableInTouchMode = true }
        val header = row().apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                header.visibility = if (insets.isVisible(WindowInsets.Type.ime())) View.GONE else View.VISIBLE
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            v.setPadding(v.paddingLeft + dp(16), v.paddingTop + dp(8),
                v.paddingRight + dp(16), v.paddingBottom + dp(8))
            insets
        }
        setContentView(root)
        header.addView(ImageView(this).apply { setImageResource(applicationInfo.icon) }, dp(32), dp(32))
        header.addView(label(applicationInfo.loadLabel(packageManager).toString(), 22, ink).apply {
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }, weight().apply { marginStart = dp(8) })
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) {
            header.addView(button("Updates") { checkForUpdates(manual = true) }.apply {
                contentDescription = "Check for updates"
            })
            if (state == null) checkForUpdates(manual = false)
        }
        root.addView(header)
        val navigation = row()
        listOf("Make", "Preview", "Read").forEachIndexed { index, name ->
            val tab = button(name) { showPage(index) }
            tabs.add(tab)
            navigation.addView(tab, weight())
        }
        root.addView(navigation)
        status = object : TextView(this) {
            override fun onTextChanged(value: CharSequence?, start: Int, before: Int, count: Int) {
                super.onTextChanged(value, start, before, count)
                visibility = if (value.isNullOrEmpty()) View.GONE else View.VISIBLE
            }
        }.apply {
            visibility = View.GONE
            textSize = 14f
            setTextColor(muted)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(0, dp(4), 0, dp(4))
        }
        root.addView(status)
        maker = card()
        reader = card()
        scroll = ScrollView(this).apply {
            addView(column().apply { addView(maker); addView(reader) })
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        output = column()
        root.addView(output, LinearLayout.LayoutParams(-1, 0, 1f))
        buildMaker()
        buildReader()
        root.addView(create)
        root.addView(saveData)
        text.setText(state?.getString("text") ?: DEFAULT_TEXT)
        fileBytes = state?.getByteArray("file"); fileName = state?.getString("name") ?: fileName
        colors.setSelection(state?.getInt("colors") ?: 0)
        updateSizes(state?.getInt("size") ?: 0)
        showPage(state?.getInt("page") ?: MAKE)
        state?.getByteArray("decoded")?.let {
            showDecoded(Decoded(it, state.getInt("corrected"), state.getInt("decodedFormat", ColorCode.FORMAT_VERSION)))
        }
        retryCapture = state?.getString("retryCapture")
        madeCode = state?.getByteArray("made")?.let { stored ->
            val format = state.getInt("madeFormat", ColorCode.FORMAT_VERSION)
            val payload = PreparedPayload.restore(stored, format, state.getBoolean("madeCompressed"))
            LastCodeStore.Code(payload, state.getInt("madeGrid", 57))
        }
        madeCode?.let { code ->
            background("", { makeBitmap(code) }, discard = { it.recycle() }) {
                // A retained encode may have completed during preview restoration.
                if (madeCode === code) showBitmap(it, code, announce = false)
                else it.recycle()
            }
        }
        if (madeCode == null && retained == null) {
            val directory = filesDir
            val store = LastCodeStore(File(directory, "last-code"))
            val sample = DEFAULT_TEXT.toByteArray(Charsets.UTF_8)
            // Only saved state can name a capture to retry, so a fresh launch has none.
            val abandonCaptures = state == null
            background("", {
                if (abandonCaptures) CameraFiles.deleteExcept(directory, null)
                val code = store.load() ?: LastCodeStore.Code(PreparedPayload.prepare(sample, ColorCode.FORMAT_VERSION), 57)
                code to makeBitmap(code)
            }, discard = { it.second.recycle() }) { (code, bitmap) ->
                // A retained encode may have completed before this restore was delivered.
                if (madeCode == null) showBitmap(bitmap, code, announce = false)
                else bitmap.recycle()
            }
        }
    }

    private fun checkForUpdates(manual: Boolean) {
        if (checkingUpdate) return
        checkingUpdate = true
        val installed = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        if (manual) Toast.makeText(this, "Checking for updates…", Toast.LENGTH_SHORT).show()
        Thread {
            val result = runCatching { ReleaseUpdates.fetch() }
            runOnUiThread {
                checkingUpdate = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess { release ->
                    if (ReleaseUpdates.isNewer(release.tag, installed)) {
                        AlertDialog.Builder(this).setTitle("Update available")
                            .setMessage("ColorCode ${release.tag} is available. Download it, then tap the completed download to install. Android may ask you to allow ColorCode to install apps.")
                            .setNegativeButton("Later", null)
                            .setPositiveButton("Download") { _, _ ->
                                runCatching { ReleaseUpdates.download(this, release) }
                                    .onFailure { Toast.makeText(this, "Couldn't start the download.", Toast.LENGTH_LONG).show() }
                            }.show()
                    } else if (manual) {
                        AlertDialog.Builder(this).setTitle("ColorCode is up to date").setPositiveButton("OK", null).show()
                    }
                }.onFailure {
                    if (manual) Toast.makeText(this, "Couldn't check for updates. Check your connection and try again.", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun buildMaker() {
        val inputs = row().apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        source = label("Text", 17, ink).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
        inputs.addView(source, weight())
        inputs.addView(button("Choose file") { openDocument("*/*", OPEN_BINARY) })
        useText = button("Use text") { fileBytes = null; updateSource() }
        maker.addView(inputs)
        maker.addView(useText)
        text = EditText(this).apply {
            hint = "Text to encode"; minLines = 3; maxLines = 5
            gravity = android.view.Gravity.TOP
            setTextColor(ink)
            // One past the input byte limit, so a cut-off paste is over the limit and cannot be encoded unnoticed.
            filters = arrayOf(object : android.text.InputFilter.LengthFilter(PreparedPayload.MAX_INPUT_BYTES + 1) {
                override fun filter(source: CharSequence?, start: Int, end: Int, dest: android.text.Spanned?, dstart: Int, dend: Int) =
                    super.filter(source, start, end, dest, dstart, dend)?.also { status.text = "That text is too long for any code, so the end was cut off." }
            })
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            contentDescription = "UTF-8 payload text"
        }
        maker.addView(text)
        counter = label("", 13, muted); maker.addView(counter)
        text.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { updateSource() }
            override fun afterTextChanged(s: Editable?) {}
        })
        colors = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("4 colors • standard", "7 colors • experimental"))
            contentDescription = "Number of data colors"
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) {}
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (::size.isInitialized) updateSizes(size.selectedItemPosition)
                }
            }
        }
        maker.addView(colors)
        colorNote = label("", 13, muted); maker.addView(colorNote)
        size = Spinner(this).apply {
            contentDescription = "Grid size and maximum byte capacity"
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) {}
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { updateSource() }
            }
        }
        maker.addView(size)
        create = button("Create code", primary = true) {
            hideKeyboard()
            val bytes = fileBytes?.copyOf() ?: text.text.toString().toByteArray(Charsets.UTF_8)
            val grid = ColorCode.grids[size.selectedItemPosition]
            val format = selectedFormat()
            val store = LastCodeStore(File(filesDir, "last-code"))
            background("Encoding ${bytes.size} bytes…", {
                val code = LastCodeStore.Code(PreparedPayload.prepare(bytes, format), grid)
                val bitmap = makeBitmap(code)
                try { store.save(code); code to bitmap }
                catch (e: Exception) { bitmap.recycle(); throw e }
            }, discard = { it.second.recycle() }) { (code, bitmap) -> showBitmap(bitmap, code) }
        }
        details = label("", 15, ink).apply { gravity = android.view.Gravity.CENTER }
        output.addView(details)
        preview = ImageView(this).apply {
            adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Generated ColorCode image"
            setBackgroundColor(Color.WHITE)
        }
        output.addView(preview, LinearLayout.LayoutParams(-1, 0, 1f))
        val exports = row()
        savePng = button("Save PNG") { createDocument("image/png", "colorcode.png", SAVE_PNG) }.apply { isEnabled = false }
        sharePng = button("Share PNG", primary = true) { share() }.apply { isEnabled = false }
        exports.addView(savePng, weight())
        exports.addView(sharePng, weight())
        output.addView(exports)
    }

    private fun buildReader() {
        val buttons = row()
        buttons.addView(button("Open image") { openDocument("image/*", OPEN_IMAGE) }, weight())
        buttons.addView(button("Camera", primary = true) {
            if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) openCamera()
            else requestPermissions(arrayOf(Manifest.permission.CAMERA), CAMERA_PERMISSION)
        }, weight())
        reader.addView(buttons)
        retryPhoto = button("Retry last photo") { readCapture() }.apply { isEnabled = false }
        reader.addView(retryPhoto)
        reader.addView(label("For best results, open a PNG. For camera scans, keep all four corners visible in even light.", 13, muted))
        result = label("Decoded text or a binary preview will appear here.", 16, ink).apply { setTextIsSelectable(true) }
        reader.addView(result)
        saveData = button("Save exact bytes") { createDocument("application/octet-stream", "decoded.bin", SAVE_DATA) }.apply { isEnabled = false }
    }

    private fun selectedFormat() =
        if (::colors.isInitialized && colors.selectedItemPosition == 1) ColorCode.SEVEN_COLOR_VERSION else ColorCode.FORMAT_VERSION
    private fun updateSizes(index: Int) {
        val format = selectedFormat()
        size.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
            ColorCode.grids.map { "$it × $it  •  ${ColorCode.capacity(it, format)} bytes" })
        size.setSelection(index.coerceIn(ColorCode.grids.indices))
        colorNote.text = if (format == ColorCode.SEVEN_COLOR_VERSION)
            "Compresses when smaller. Compressed codes require an updated reader. Use even light for photos."
        else "Blue • teal • red • yellow"
        updateSource()
    }
    private fun updateSource() {
        if (!::counter.isInitialized) return
        val bytes = fileBytes ?: text.text.toString().toByteArray(Charsets.UTF_8)
        val grid = if (::size.isInitialized) ColorCode.grids[size.selectedItemPosition.coerceAtLeast(0)] else 57
        val format = selectedFormat()
        val cap = ColorCode.capacity(grid, format)
        val tooLarge = bytes.size > PreparedPayload.MAX_INPUT_BYTES
        val stored = if (tooLarge) bytes.size else PreparedPayload.prepare(bytes, format).storedBytes.size
        val prefix = if (stored < bytes.size) "${bytes.size} bytes → " else ""
        val hint = when {
            tooLarge -> " • input limit is 65,536 bytes"
            stored <= cap -> ""
            stored <= ColorCode.capacity(129, format) -> " • choose a larger grid"
            format == ColorCode.FORMAT_VERSION -> " • try 7 colors or less data"
            else -> " • use less data"
        }
        counter.text = "$prefix$stored / $cap bytes$hint"
        counter.setTextColor(if (stored > cap) Color.rgb(170, 45, 45) else muted)
        val file = fileBytes != null
        source.text = if (file) fileName else "Text"
        text.visibility = if (file) View.GONE else View.VISIBLE
        useText.visibility = if (file) View.VISIBLE else View.GONE
    }

    private fun hideKeyboard() {
        text.clearFocus()
        getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            .hideSoftInputFromWindow(text.windowToken, 0)
    }

    private fun showPage(index: Int) {
        if (page != index) {
            hideKeyboard()
            status.text = ""
        }
        page = index
        tabs.forEachIndexed { i, tab -> tab.isSelected = i == page }
        maker.visibility = if (page == MAKE) View.VISIBLE else View.GONE
        create.visibility = maker.visibility
        reader.visibility = if (page == READ) View.VISIBLE else View.GONE
        saveData.visibility = if (page == READ && decoded != null) View.VISIBLE else View.GONE
        output.visibility = if (page == PREVIEW) View.VISIBLE else View.GONE
        scroll.visibility = if (page == PREVIEW) View.GONE else View.VISIBLE
        scroll.scrollTo(0, 0)
    }

    private fun showBitmap(bitmap: Bitmap, code: LastCodeStore.Code, announce: Boolean = true) {
        pngBitmap?.recycle(); pngBitmap = bitmap; madeCode = code
        val (payload, grid) = code
        preview.setImageDrawable(android.graphics.drawable.BitmapDrawable(resources, bitmap).apply { isFilterBitmap = false })
        savePng.isEnabled = true; sharePng.isEnabled = true
        val stored = if (payload.compressed) " → ${payload.storedBytes.size} stored" else ""
        details.text = "Last code • ${payload.bytes.size} bytes$stored • $grid × $grid • ${colorCount(code.format)} colors"
        if (announce) {
            showPage(PREVIEW)
            status.text = ""
        }
    }
    private fun showDecoded(value: Decoded) {
        decoded = value.bytes
        correctedBytes = value.correctedBytes
        decodedFormat = value.formatVersion
        val utf8 = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(value.bytes)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) { null }
        val hex = value.bytes.take(256).joinToString(" ") { "%02x".format(it.toInt() and 255) }
        result.text = "${value.bytes.size} exact bytes • ${value.correctedBytes} bytes corrected • ${colorCount(value.formatVersion)} colors\n" +
            if (utf8 != null) "UTF-8\n\n${utf8.replace("\u0000", "\\0")}" else "Binary • hex preview\n\n$hex${if (value.bytes.size > 256) "\n…" else ""}"
        saveData.isEnabled = true
        if (page == READ) {
            saveData.visibility = View.VISIBLE
            scroll.scrollTo(0, 0)
            status.text = "Decoded successfully. Checksum verified."
        }
    }

    @Deprecated("Framework activity results retained for a dependency-free offline build")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        if (requestCode == CAMERA) {
            showPage(READ)
            @Suppress("DEPRECATION") // The typed replacement needs API 33.
            val live = data?.getSerializableExtra(CameraActivity.LIVE_RESULT) as? Decoded
            // A live read has no photo of its own, so an earlier photo that failed can still be retried.
            if (live != null) { showDecoded(live); return }
            val name = data?.getStringExtra(CameraFiles.RESULT_NAME) ?: return
            try { CameraFiles.resolve(filesDir, name) }
            catch (_: java.io.IOException) { status.text = "Camera returned an invalid capture."; return }
            retryCapture = name
            CameraFiles.deleteExcept(filesDir, name)
            readCapture()
            return
        }
        val uri = data?.data ?: return
        val resolver = applicationContext.contentResolver
        when (requestCode) {
            OPEN_BINARY -> background("Opening file…", {
                resolver.openInputStream(uri)?.use { readLimited(it, PreparedPayload.MAX_INPUT_BYTES) }
                    ?: throw CodeException("Cannot open file")
            }) { fileBytes = it; fileName = uri.lastPathSegment?.substringAfterLast('/') ?: "Binary file"; updateSource(); status.text = "File loaded. Choose a grid and create the code." }
            OPEN_IMAGE -> {
                clearDecoded()
                background("Reading image…", {
                    readImage {
                        resolver.openInputStream(uri)?.use { readLimited(it, 24 * 1024 * 1024) }
                            ?: throw CodeException("Cannot open image")
                    }
                }) { showDecoded(it) }
            }
            SAVE_PNG -> {
                // Recreate from saved payload state: the file picker may outlive this Activity.
                val code = madeCode ?: return
                background("Saving PNG…", {
                    val bitmap = makeBitmap(code)
                    try {
                        resolver.openOutputStream(uri, "wt")?.use { if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw CodeException("PNG encoding failed") }
                            ?: throw CodeException("Cannot write PNG")
                    } finally { bitmap.recycle() }
                }) { status.text = "Lossless PNG saved." }
            }
            SAVE_DATA -> {
                val bytes = decoded?.copyOf() ?: return
                background("Saving bytes…", {
                    resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: throw CodeException("Cannot write file")
                }) { status.text = "Saved ${bytes.size} exact bytes." }
            }
        }
    }
    private fun readCapture() {
        val name = retryCapture ?: return
        val directory = filesDir
        clearDecoded()
        background("Reading camera capture…", {
            val capture = CameraFiles.resolve(directory, name)
            readImage { capture.inputStream().use { readLimited(it, 24 * 1024 * 1024) } }
        }) {
            showDecoded(it)
            // Delete only after successful delivery. Detached/failed work retains retry input.
            CameraFiles.delete(directory, name)
            if (retryCapture == name) retryCapture = null
        }
    }
    private fun clearDecoded() {
        decoded = null; correctedBytes = 0; saveData.isEnabled = false
        saveData.visibility = View.GONE
        result.text = "No verified payload from this attempt yet."
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CAMERA_PERMISSION) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) openCamera()
            else status.text = "Camera permission was denied. You can still open an image."
        }
    }
    private fun openCamera() {
        try { startActivityForResult(Intent(this, CameraActivity::class.java), CAMERA) }
        catch (e: Exception) { status.text = "Camera unavailable: ${e.message}" }
    }
    private fun openDocument(type: String, request: Int) = launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { this.type = type; addCategory(Intent.CATEGORY_OPENABLE) }, request)
    private fun createDocument(type: String, name: String, request: Int) = launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply { this.type = type; addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_TITLE, name) }, request)
    private fun launch(intent: Intent, request: Int) {
        try { startActivityForResult(intent, request) } catch (_: android.content.ActivityNotFoundException) { status.text = "No file picker is available on this device." }
    }
    private fun share() {
        val code = madeCode ?: return
        val app = applicationContext
        background("Preparing PNG…", {
            val store = SharedPngStore(File(app.filesDir, "shared-png"), authority = "${app.packageName}.share")
            store.cleanup { app.revokeUriPermission(Uri.parse(it), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val bitmap = makeBitmap(code)
            try {
                store.create { if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw CodeException("PNG encoding failed") }
            } finally { bitmap.recycle() }
        }) { shared ->
            val uri = Uri.parse(shared)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"; putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri("ColorCode PNG", uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try { startActivity(Intent.createChooser(send, "Share lossless PNG")); status.text = "PNG ready to share. This link expires in 7 days; Save PNG keeps a copy." }
            catch (_: android.content.ActivityNotFoundException) { status.text = "No sharing app is available. Use Save PNG." }
        }
    }
    private fun <T> background(message: String, task: () -> T, discard: (T) -> Unit = {},
                               done: MainActivity.(T) -> Unit) {
        work.submit(message, task, done, { status.text = it.message ?: "Operation failed. Retry the input." }, discard)
    }
    private fun setWorkStatus(message: String?) {
        val idle = message == null
        actions.forEach { it.isEnabled = idle }
        savePng.isEnabled = idle && pngBitmap != null; sharePng.isEnabled = idle && pngBitmap != null
        saveData.isEnabled = idle && decoded != null
        retryPhoto.visibility = if (retryCapture != null && idle) View.VISIBLE else View.GONE
        retryPhoto.isEnabled = idle && retryCapture != null
        if (!message.isNullOrEmpty()) status.text = message
    }
    override fun onSaveInstanceState(out: Bundle) {
        work.detach(this)
        out.putString("text", text.text.toString()); out.putByteArray("file", fileBytes); out.putString("name", fileName)
        out.putInt("size", size.selectedItemPosition); out.putInt("page", page); out.putByteArray("decoded", decoded)
        out.putInt("colors", colors.selectedItemPosition)
        out.putInt("corrected", correctedBytes); out.putInt("decodedFormat", decodedFormat)
        madeCode?.let {
            out.putByteArray("made", it.payload.storedBytes)
            out.putBoolean("madeCompressed", it.payload.compressed)
            out.putInt("madeGrid", it.grid)
            out.putInt("madeFormat", it.format)
        }
        out.putString("retryCapture", retryCapture)
        super.onSaveInstanceState(out)
    }
    @Deprecated("Framework non-configuration retention keeps the offline build dependency-free")
    override fun onRetainNonConfigurationInstance(): Any = work
    override fun onResume() { super.onResume(); work.attach(this) }
    override fun onPause() { work.detach(this); super.onPause() }
    override fun onDestroy() {
        work.detach(this)
        if (!isChangingConfigurations) work.close()
        preview.setImageDrawable(null); pngBitmap?.recycle(); pngBitmap = null
        super.onDestroy()
    }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    private fun weight() = LinearLayout.LayoutParams(0, -2, 1f)
    private fun card() = column().apply {
        setPadding(dp(16), dp(12), dp(16), dp(16))
        background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(18).toFloat() }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
    }
    private fun label(value: String, sp: Int, color: Int) = TextView(this).apply {
        text = value; textSize = sp.toFloat(); setTextColor(color); setPadding(0, dp(6), 0, dp(6))
    }
    private fun button(value: String, primary: Boolean = false, action: () -> Unit) = Button(this).apply {
        text = value
        isAllCaps = false
        minimumHeight = dp(48)
        minWidth = 0
        setPadding(dp(10), dp(6), dp(10), dp(6))
        val states = arrayOf(intArrayOf(-android.R.attr.state_enabled),
            intArrayOf(android.R.attr.state_selected), intArrayOf())
        backgroundTintList = android.content.res.ColorStateList(states,
            intArrayOf(tint, navy, if (primary) teal else tint))
        setTextColor(android.content.res.ColorStateList(states,
            intArrayOf(muted, Color.WHITE, if (primary) Color.WHITE else navy)))
        setOnClickListener { action() }
        actions.add(this)
    }
    companion object {
        private const val MAKE = 0
        private const val PREVIEW = 1
        private const val READ = 2
        private const val DEFAULT_TEXT = "Color is data. 🌈"
        private const val OPEN_BINARY = 10; private const val OPEN_IMAGE = 11; private const val SAVE_PNG = 12
        private const val SAVE_DATA = 13; private const val CAMERA = 14; private const val CAMERA_PERMISSION = 15
    }
}

private fun colorCount(format: Int) = when (format) {
    ColorCode.SEVEN_COLOR_VERSION -> "seven"
    ColorCode.FIVE_COLOR_VERSION -> "five"
    else -> "four"
}

private fun makeBitmap(code: LastCodeStore.Code): Bitmap {
    val raster = SquareRenderer.render(ColorCode.encode(code.payload, code.grid), 8)
    return Bitmap.createBitmap(raster.pixels, raster.width, raster.height, Bitmap.Config.ARGB_8888)
}

private fun readImage(input: () -> ByteArray): Decoded {
    val data = loadImage(input, {}) { it }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth.toLong() * bounds.outHeight > 200_000_000)
        throw CodeException("Unsupported image or excessive image dimensions")
    val runtime = Runtime.getRuntime()
    val available = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
    return readAtSamples(imageSamples(bounds.outWidth, bounds.outHeight, available)) { sample ->
        loadImage(decode = {
            BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply {
                inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888
            }) ?: throw CodeException("Cannot open image")
        }, recycle = { it.recycle() }, read = { bitmap ->
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            ColorCode.decode(Raster(bitmap.width, bitmap.height, pixels))
        })
    }
}

internal fun readLimited(input: InputStream, maximum: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = input.read(buffer, 0, minOf(buffer.size, maximum + 1 - output.size()))
        if (count < 0) break
        if (count == 0) throw CodeException("Input stream stopped making progress")
        output.write(buffer, 0, count)
        if (output.size() > maximum) throw CodeException("File exceeds the $maximum byte limit")
    }
    return output.toByteArray()
}
