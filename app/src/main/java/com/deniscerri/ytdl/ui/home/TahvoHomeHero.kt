package com.deniscerri.ytdl.ui.home

import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.text.Editable
import android.text.TextWatcher
import android.util.Patterns
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.HistoryItem
import com.deniscerri.ytdl.ui.browser.TahvoBrowserActivity
import com.deniscerri.ytdl.util.Extensions.loadThumbnail
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.TahvoSites
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.squareup.picasso.Callback
import com.squareup.picasso.Picasso
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * TAHVO home screen block shown when there are no results on screen.
 * The smart bar decides by what was typed: a link is analyzed by the normal extraction pipeline,
 * a bare site name opens the TAHVO browser, and words go to the keyword search.
 */
class TahvoHomeHero(
    private val root: View,
    private val lifecycleOwner: LifecycleOwner,
    private val onAnalyze: (String) -> Unit,
    private val onKeywordSearch: (String) -> Unit,
    private val onViewAllDownloads: () -> Unit,
    private val onUpdateClick: () -> Unit,
) {
    private val context: Context = root.context
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    private val urlInput: EditText = root.findViewById(R.id.tahvo_url_input)
    private val urlError: TextView = root.findViewById(R.id.tahvo_url_error)
    private val pasteBtn: ImageButton = root.findViewById(R.id.tahvo_paste_btn)
    private val recentList: LinearLayout = root.findViewById(R.id.tahvo_recent_list)
    private val recentEmpty: TextView = root.findViewById(R.id.tahvo_recent_empty)
    private val updateStrip: View = root.findViewById(R.id.tahvo_update_strip)
    private val clipCard: View = root.findViewById(R.id.tahvo_clip_card)
    private val sitesGroup: ChipGroup = root.findViewById(R.id.tahvo_sites)
    private val sitesEdit: MaterialButton = root.findViewById(R.id.tahvo_sites_edit)
    private var editingSites = false
    private var clipLink: String? = null

    fun bind() {
        pasteBtn.setOnClickListener { pasteFromClipboard() }
        root.findViewById<ImageButton>(R.id.tahvo_go_btn).setOnClickListener { submit() }
        root.findViewById<MaterialButton>(R.id.tahvo_view_all_btn).setOnClickListener { onViewAllDownloads() }
        root.findViewById<MaterialButton>(R.id.tahvo_update_btn).setOnClickListener { onUpdateClick() }
        updateStrip.setOnClickListener { onUpdateClick() }
        urlInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                submit(); true
            } else false
        }
        urlInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                showError(null)
                pasteBtn.isVisible = s.isNullOrEmpty()
            }
        })
        root.findViewById<MaterialButton>(R.id.tahvo_clip_download).setOnClickListener {
            clipLink?.let { link ->
                rememberClipHandled(link)
                clipCard.isVisible = false
                onAnalyze(link)
            }
        }
        root.findViewById<MaterialButton>(R.id.tahvo_clip_dismiss).setOnClickListener {
            clipLink?.let { rememberClipHandled(it) }
            clipCard.isVisible = false
        }
        sitesEdit.setOnClickListener {
            editingSites = !editingSites
            sitesEdit.setText(if (editingSites) R.string.tahvo_done else R.string.tahvo_edit)
            buildSites()
        }
        buildSites()
        observeRecentDownloads()
    }

    fun setVisible(visible: Boolean) {
        root.isVisible = visible
    }

    fun onResume() {
        // a site added from the browser shows up when coming back
        if (!editingSites) buildSites()
    }

    fun clearInput() {
        urlInput.setText("")
        showError(null)
    }

    fun setUpdateAvailable(available: Boolean) {
        updateStrip.isVisible = available
    }

    /** Shows the card for the first link found in the clipboard, once per link. */
    fun showClipboardLinks(links: List<String>?) {
        val link = links?.firstOrNull()?.let { normalize(extractLink(it)) }
        if (link == null || !isValidLink(link) || link == prefs.getString(PREF_CLIP_HANDLED, null)) {
            clipCard.isVisible = false
            clipLink = null
            return
        }
        clipLink = link
        root.findViewById<TextView>(R.id.tahvo_clip_title).text =
            context.getString(R.string.tahvo_clip_video_from, TahvoSites.niceName(link))
        root.findViewById<TextView>(R.id.tahvo_clip_url).text = link.removePrefix("https://").removePrefix("http://")
        clipCard.isVisible = true
    }

    private fun rememberClipHandled(link: String) {
        prefs.edit().putString(PREF_CLIP_HANDLED, link).apply()
    }

    private fun submit() {
        val text = urlInput.text?.toString().orEmpty().trim()
        if (text.isEmpty()) {
            showError(context.getString(R.string.tahvo_empty_url))
            return
        }
        hideKeyboard()
        val link = normalize(extractLink(text))
        when {
            isValidLink(link) && hasPath(link) -> onAnalyze(link)
            // a bare address such as "vimeo.com" is a site to browse, not a video
            isValidLink(link) -> TahvoBrowserActivity.open(context, link)
            else -> onKeywordSearch(text)
        }
    }

    private fun showError(message: String?) {
        urlError.text = message
        urlError.isVisible = message != null
    }

    private fun hideKeyboard() {
        urlInput.clearFocus()
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(urlInput.windowToken, 0)
    }

    private fun isValidLink(text: String): Boolean {
        if (text.contains(' ')) return false
        return Patterns.WEB_URL.matcher(text).matches() &&
            (text.startsWith("http://") || text.startsWith("https://"))
    }

    private fun hasPath(link: String): Boolean {
        val uri = android.net.Uri.parse(link)
        return !uri.path.isNullOrBlank() && uri.path != "/" || !uri.query.isNullOrBlank()
    }

    /** Keeps only the link when a share text such as "Watch this! https://..." was pasted. */
    private fun extractLink(text: String): String = Regex("https?://\\S+").find(text)?.value ?: text.trim()

    /** Accepts links pasted without a scheme, e.g. "vt.tiktok.com/abc". */
    private fun normalize(text: String): String {
        val t = text.trim()
        return if (!t.startsWith("http://") && !t.startsWith("https://") && !t.contains(' ') &&
            Patterns.WEB_URL.matcher(t).matches()) "https://$t" else t
    }

    private fun pasteFromClipboard() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
        if (text.isNullOrEmpty()) {
            Toast.makeText(context, R.string.tahvo_clipboard_empty, Toast.LENGTH_SHORT).show()
            return
        }
        urlInput.setText(extractLink(text))
        urlInput.setSelection(urlInput.length())
    }

    private fun buildSites() {
        sitesGroup.removeAllViews()
        val inflater = LayoutInflater.from(context)
        TahvoSites.load(context).forEach { site ->
            val v = inflater.inflate(R.layout.tahvo_site_pill, sitesGroup, false)
            v.findViewById<TextView>(R.id.tahvo_site_name).text = site.name
            v.findViewById<View>(R.id.tahvo_site_remove).isVisible = editingSites
            loadFavicon(v.findViewById(R.id.tahvo_site_icon), site)
            if (editingSites) {
                v.contentDescription = context.getString(R.string.tahvo_remove_site, site.name)
                v.setOnClickListener {
                    TahvoSites.remove(context, site)
                    buildSites()
                }
            } else {
                v.contentDescription = site.name
                v.setOnClickListener { TahvoBrowserActivity.open(context, site.url) }
            }
            sitesGroup.addView(v)
        }
        val add = inflater.inflate(R.layout.tahvo_site_add_pill, sitesGroup, false)
        add.contentDescription = context.getString(R.string.tahvo_add_site)
        add.setOnClickListener { showAddSiteDialog() }
        sitesGroup.addView(add)
    }

    private fun loadFavicon(icon: ImageView, site: TahvoSites.Site) {
        val fallbackTint = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.tahvo_accent_text))
        icon.imageTintList = fallbackTint
        icon.setImageResource(R.drawable.ic_tahvo_globe)
        // the icon comes from the site itself; the globe stays when it can't be loaded
        Picasso.get()
            .load("https://${site.host}/favicon.ico")
            .resize(64, 64)
            .onlyScaleDown()
            .noPlaceholder()
            .into(icon, object : Callback {
                override fun onSuccess() { icon.imageTintList = null }
                override fun onError(e: Exception?) {
                    icon.imageTintList = fallbackTint
                    icon.setImageResource(R.drawable.ic_tahvo_globe)
                }
            })
    }

    private fun showAddSiteDialog() {
        val v = LayoutInflater.from(context).inflate(R.layout.tahvo_add_site_dialog, null)
        val nameLayout = v.findViewById<TextInputLayout>(R.id.tahvo_add_name_layout)
        val urlLayout = v.findViewById<TextInputLayout>(R.id.tahvo_add_url_layout)
        val nameInput = v.findViewById<TextInputEditText>(R.id.tahvo_add_name)
        val urlField = v.findViewById<TextInputEditText>(R.id.tahvo_add_url)
        nameLayout.hint = context.getString(R.string.tahvo_add_site_name)
        urlLayout.hint = context.getString(R.string.tahvo_add_site_url)
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.tahvo_add_site)
            .setView(v)
            .setNegativeButton(R.string.tahvo_cancel, null)
            .setPositiveButton(R.string.tahvo_add, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val url = normalize(urlField.text?.toString().orEmpty())
                if (!isValidLink(url)) {
                    urlLayout.error = context.getString(R.string.tahvo_invalid_url)
                    return@setOnClickListener
                }
                val added = TahvoSites.add(context, nameInput.text?.toString().orEmpty(), url)
                Toast.makeText(context, if (added) R.string.tahvo_site_added else R.string.tahvo_site_exists, Toast.LENGTH_SHORT).show()
                buildSites()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun observeRecentDownloads() {
        val dao = DBManager.getInstance(context).historyDao
        lifecycleOwner.lifecycleScope.launch {
            dao.getAllHistory()
                .map { list -> list.sortedByDescending { it.time }.take(3) }
                .collectLatest { renderRecent(it) }
        }
    }

    private fun renderRecent(items: List<HistoryItem>) {
        recentList.removeAllViews()
        recentEmpty.isVisible = items.isEmpty()
        val inflater = LayoutInflater.from(context)
        val hideThumb = prefs.getStringSet("hide_thumbnails", emptySet())!!.contains("downloads")
        items.forEach { item ->
            val v = inflater.inflate(R.layout.tahvo_recent_item, recentList, false)
            v.findViewById<TextView>(R.id.tahvo_recent_title).text = item.title.ifBlank { item.url }
            val size = if (item.filesize > 1) FileUtil.convertFileSize(item.filesize) else null
            val quality = item.format.format_note.takeIf { it.isNotBlank() }
            v.findViewById<TextView>(R.id.tahvo_recent_meta).text =
                listOfNotNull(quality, size, item.website.takeIf { it.isNotBlank() }).joinToString(" · ")
            v.findViewById<ImageView>(R.id.tahvo_recent_type).setImageResource(
                when (item.type) {
                    DownloadType.audio -> R.drawable.ic_music
                    DownloadType.video -> R.drawable.ic_video
                    else -> R.drawable.ic_terminal
                }
            )
            val thumb = v.findViewById<ImageView>(R.id.tahvo_recent_thumb)
            thumb.clipToOutline = true
            thumb.loadThumbnail(hideThumb, item.thumb)
            v.setOnClickListener {
                val path = item.downloadPath.firstOrNull { FileUtil.exists(it) }
                if (path == null) {
                    Toast.makeText(context, R.string.tahvo_file_missing, Toast.LENGTH_SHORT).show()
                } else {
                    FileUtil.openFileIntent(context, path)
                }
            }
            recentList.addView(v)
        }
    }

    companion object {
        private const val PREF_CLIP_HANDLED = "tahvo_clip_handled"
    }
}
