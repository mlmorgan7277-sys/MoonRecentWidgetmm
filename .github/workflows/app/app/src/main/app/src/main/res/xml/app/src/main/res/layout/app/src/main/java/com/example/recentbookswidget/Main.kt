package com.example.recentbookswidget

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile
import org.json.JSONArray
import org.json.JSONObject

data class RecentBook(val name: String, val uriString: String)

object BookStore {
    private const val PREFS = "recent_books_prefs"
    private const val KEY_RECENTS = "recents_json"
    private const val KEY_FOLDER = "folder_uri"

    fun saveFolderUri(context: Context, uri: Uri) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_FOLDER, uri.toString()).apply()
    }

    fun getFolderUri(context: Context): Uri? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_FOLDER, null)?.let { Uri.parse(it) }

    fun getRecentBooks(context: Context): List<RecentBook> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_RECENTS, "[]") ?: "[]"
        val arr = JSONArray(raw)
        return List(arr.length()) { i ->
            val obj = arr.getJSONObject(i)
            RecentBook(obj.getString("name"), obj.getString("uri"))
        }
    }

    fun recordBookOpened(context: Context, book: RecentBook) {
        val list = getRecentBooks(context).filterNot { it.uriString == book.uriString }.toMutableList()
        list.add(0, book)
        val trimmed = list.take(5)
        val arr = JSONArray()
        trimmed.forEach { b ->
            arr.put(JSONObject().apply {
                put("name", b.name)
                put("uri", b.uriString)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_RECENTS, arr.toString()).apply()
        refreshWidgets(context)
    }

    fun refreshWidgets(context: Context) {
        val mgr = AppWidgetManager.getInstance(context)
        val ids = mgr.getAppWidgetIds(ComponentName(context, RecentBooksWidgetProvider::class.java))
        val intent = Intent(context, RecentBooksWidgetProvider::class.java).apply {
            action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
        }
        context.sendBroadcast(intent)
    }

    fun openInMoonReader(context: Context, book: RecentBook) {
        recordBookOpened(context, book)
        val uri = Uri.parse(book.uriString)
        val mime = if (book.name.lowercase().endsWith(".pdf")) "application/pdf" else "application/epub+zip"
        val packages = listOf("com.flyersoft.moonreaderp", "com.flyersoft.moonreader")

        for (pkg in packages) {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                setPackage(pkg)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (intent.resolveActivity(context.packageManager) != null) {
                context.startActivity(intent)
                return
            }
        }
        try {
            val fallback = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(fallback, "Open with Moon+ Reader").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (e: Exception) {
            Toast.makeText(context, "Could not open file: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}

class RecentBooksWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, widgetIds: IntArray) {
        val books = BookStore.getRecentBooks(context)
        val slotIds = intArrayOf(
            R.id.book_slot_0, R.id.book_slot_1, R.id.book_slot_2, R.id.book_slot_3, R.id.book_slot_4
        )

        for (appWidgetId in widgetIds) {
            val views = RemoteViews(context.packageName, R.layout.widget_recent_books)

            val browseIntent = Intent(context, MainActivity::class.java)
            val browsePi = PendingIntent.getActivity(
                context, 99, browseIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_browse_btn, browsePi)

            for (i in slotIds.indices) {
                if (i < books.size) {
                    val book = books[i]
                    val cleanName = book.name.substringBeforeLast(".")
                    views.setViewVisibility(slotIds[i], View.VISIBLE)
                    views.setTextViewText(slotIds[i], "📖  $cleanName")

                    val openIntent = Intent(context, OpenBookActivity::class.java).apply {
                        putExtra("name", book.name)
                        putExtra("uri", book.uriString)
                    }
                    val openPi = PendingIntent.getActivity(
                        context, i, openIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    views.setOnClickPendingIntent(slotIds[i], openPi)
                } else if (i == 0 && books.isEmpty()) {
                    views.setViewVisibility(slotIds[i], View.VISIBLE)
                    views.setTextViewText(slotIds[i], "Tap + Books to choose your novels")
                    views.setOnClickPendingIntent(slotIds[i], browsePi)
                } else {
                    views.setViewVisibility(slotIds[i], View.GONE)
                }
            }
            manager.updateAppWidget(appWidgetId, views)
        }
    }
}

class OpenBookActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val name = intent.getStringExtra("name")
        val uri = intent.getStringExtra("uri")
        if (name != null && uri != null) {
            BookStore.openInMoonReader(this, RecentBook(name, uri))
        }
        finish()
    }
}

class MainActivity : AppCompatActivity() {

    private val allBooks = mutableListOf<RecentBook>()
    private lateinit var listView: ListView
    private lateinit var searchBox: EditText
    private lateinit var statusText: TextView

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            BookStore.saveFolderUri(this, uri)
            loadFolderBooks(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0E0E10"))
            setPadding(36, 36, 36, 36)
        }

        val pickBtn = Button(this).apply {
            text = "Choose Novels / Books Folder"
            setBackgroundColor(Color.parseColor("#2563EB"))
            setTextColor(Color.WHITE)
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setOnClickListener { pickFolder.launch(null) }
        }

        searchBox = EditText(this).apply {
            hint = "Search books..."
            setHintTextColor(Color.GRAY)
            setTextColor(Color.WHITE)
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) = refreshList()
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }

        statusText = TextView(this).apply {
            setTextColor(Color.parseColor("#9CA3AF"))
            textSize = 14f
            setPadding(0, 12, 0, 12)
        }

        listView = ListView(this).apply {
            dividerHeight = 2
            setOnItemClickListener { _, _, pos, _ ->
                val filtered = getFilteredBooks()
                if (pos in filtered.indices) {
                    BookStore.openInMoonReader(this@MainActivity, filtered[pos])
                }
            }
        }

        root.addView(pickBtn)
        root.addView(searchBox)
        root.addView(statusText)
        root.addView(listView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        BookStore.getFolderUri(this)?.let { loadFolderBooks(it) }
            ?: run { statusText.text = "Tap the button above to pick your Downloads/Novels folder." }
    }

    private fun loadFolderBooks(treeUri: Uri) {
        allBooks.clear()
        val rootDoc = DocumentFile.fromTreeUri(this, treeUri)
        if (rootDoc != null) scanDir(rootDoc, 0)
        allBooks.sortBy { it.name.lowercase() }
        statusText.text = "Found ${allBooks.size} books. Tap any book to open in Moon+ Reader:"
        refreshList()
    }

    private fun scanDir(dir: DocumentFile, depth: Int) {
        if (depth > 2) return
        for (file in dir.listFiles()) {
            if (file.isDirectory) {
                scanDir(file, depth + 1)
            } else {
                val n = file.name ?: continue
                val low = n.lowercase()
                if (low.endsWith(".epub") || low.endsWith(".pdf")) {
                    allBooks.add(RecentBook(n, file.uri.toString()))
                }
            }
        }
    }

    private fun getFilteredBooks(): List<RecentBook> {
        val q = searchBox.text.toString().trim().lowercase()
        return if (q.isEmpty()) allBooks else allBooks.filter { it.name.lowercase().contains(q) }
    }

    private fun refreshList() {
        val shown = getFilteredBooks().map { it.name.substringBeforeLast(".") }
        listView.adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, shown) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getView(position, convertView, parent) as TextView
                tv.setTextColor(Color.WHITE)
                tv.textSize = 18f
                tv.setTypeface(null, Typeface.BOLD)
                tv.setPadding(12, 24, 12, 24)
                return tv
            }
        }
    }
}
