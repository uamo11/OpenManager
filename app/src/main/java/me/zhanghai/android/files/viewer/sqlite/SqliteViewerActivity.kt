/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.sqlite

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.widget.Toolbar
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.applyEdgeToEdgeInsets
import me.zhanghai.android.files.ui.isUiAlive
import me.zhanghai.android.files.util.extraPath
import java.io.File
import java.io.FileOutputStream

class SqliteViewerActivity : AppActivity() {
    private lateinit var toolbar: Toolbar
    private lateinit var spnTables: Spinner
    private lateinit var tvTableInfo: TextView
    private lateinit var tableData: TableLayout
    private lateinit var pbLoading: ProgressBar
    private lateinit var tvEmpty: TextView
    private lateinit var btnPrevPage: Button
    private lateinit var btnNextPage: Button
    private lateinit var tvPageInfo: TextView
    private lateinit var palette: OpenManagerPalette

    private var db: SQLiteDatabase? = null
    /** Our own folder holding the copy of the database and its -wal/-shm/-journal. */
    private var workDir: File? = null
    private var workFile: File? = null
    /** Where the database came from, when it can be written back (not inside an archive). */
    private var sourcePath: Path? = null
    private var journalHeader: ByteArray? = null
    private var isModified = false
    private var isSaving = false
    private var currentTable: String = ""
    private var currentPage: Int = 1
    private var totalRows: Int = 0
    private val pageSize: Int = 100
    private var initJob: Job? = null
    private var loadJob: Job? = null

    private class Cell(val text: String, val type: Int)

    /**
     * Which row a changed cell belongs to: its rowid, or for a WITHOUT ROWID table (none) its
     * primary key, as MT Manager edits them. [columns] are SQL expressions ("rowid" or quoted
     * names); [values] are bound as read, so a text key is matched as text.
     */
    private class RowKey(val columns: List<String>, val values: Array<Any?>, val label: String)

    private data class TablePageData(
        val columnNames: List<String>,
        val rows: List<List<Cell>>,
        /** Each row's key; null when the table has neither rowid nor primary key (a view). */
        val rowKeys: List<RowKey>?,
        val totalRows: Int,
        val page: Int,
        val totalPages: Int
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sqlite_viewer)
        palette = OpenManagerPalette.from(this)

        toolbar = findViewById(R.id.toolbarSqlite)
        spnTables = findViewById(R.id.spnTables)
        tvTableInfo = findViewById(R.id.tvTableInfo)
        tableData = findViewById(R.id.tableData)
        pbLoading = findViewById(R.id.pbLoading)
        tvEmpty = findViewById(R.id.tvEmpty)
        btnPrevPage = findViewById(R.id.btnPrevPage)
        btnNextPage = findViewById(R.id.btnNextPage)
        tvPageInfo = findViewById(R.id.tvPageInfo)
        toolbar.applyEdgeToEdgeInsets(applyTop = true, applyHorizontal = true)
        findViewById<View>(R.id.layoutPagination).applyEdgeToEdgeInsets(applyBottom = true, applyHorizontal = true)
        applyPaletteTheme()

        toolbar.setNavigationOnClickListener { handleBack() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBack()
            }
        })

        val path = intent.extraPath
        val externalUri = intent.data
        if (path == null && externalUri == null) {
            Toast.makeText(this, R.string.om_sqlite_invalid_path, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val displayName = path?.fileName?.toString()
            ?: externalUri?.lastPathSegment?.substringAfterLast('/')?.ifBlank { "database.db" }
            ?: "database.db"
        toolbar.title = displayName
        toolbar.subtitle = getString(R.string.om_sqlite_subtitle)

        btnPrevPage.setOnClickListener {
            if (currentPage > 1) {
                currentPage--
                loadTableData()
            }
        }

        btnNextPage.setOnClickListener {
            if (currentPage * pageSize < totalRows) {
                currentPage++
                loadTableData()
            }
        }

        sourcePath = path?.takeIf { !it.isArchivePath }
        if (sourcePath != null) {
            toolbar.inflateMenu(R.menu.sqlite_viewer)
            toolbar.menu.findItem(R.id.action_save)?.icon?.setTint(
                if (palette.isDark && !palette.isAmoled) Color.WHITE else palette.iconTint
            )
            toolbar.setOnMenuItemClickListener { item ->
                if (item.itemId == R.id.action_save) {
                    saveDatabase(null)
                    true
                } else {
                    false
                }
            }
            updateSaveAction()
        }

        initDatabaseAsync(path = path, externalUri = externalUri)
    }

    private fun updateSaveAction() {
        toolbar.menu.findItem(R.id.action_save)?.let {
            it.isEnabled = isModified && !isSaving
            it.icon?.alpha = if (it.isEnabled) 255 else 90
        }
    }

    private fun handleBack() {
        if (!isModified) {
            finish()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(toolbar.title)
            .setMessage(R.string.om_sqlite_unsaved_changes)
            .setPositiveButton(R.string.save) { _, _ -> saveDatabase { finish() } }
            .setNegativeButton(R.string.discard) { _, _ -> finish() }
            .setNeutralButton(android.R.string.cancel, null)
            .show()
    }

    private fun applyPaletteTheme() {
        if (palette.isDark && !palette.isAmoled) return
        findViewById<View>(R.id.rootSqlite)?.setBackgroundColor(palette.screenBg)
        toolbar.setBackgroundColor(palette.toolbarBg)
        toolbar.setTitleTextColor(palette.textPrimary)
        toolbar.setSubtitleTextColor(palette.textSecondary)
        toolbar.navigationIcon?.setTint(palette.iconTint)
        findViewById<View>(R.id.layoutTableSelector)?.setBackgroundColor(palette.appBarBg)
        findViewById<ImageView>(R.id.ivTableIcon)?.setColorFilter(palette.iconTint)
        spnTables.setPopupBackgroundDrawable(ColorDrawable(palette.dialogBg))
        tvTableInfo.setTextColor(palette.textSecondary)
        findViewById<View>(R.id.dividerSqlite)?.setBackgroundColor(palette.dividerLineColor)
        tvEmpty.setTextColor(palette.textSecondary)
        findViewById<View>(R.id.layoutPagination)?.setBackgroundColor(palette.bottomBarBg)
        tvPageInfo.setTextColor(palette.textPrimary)
        btnPrevPage.setTextColor(palette.accentColor)
        btnNextPage.setTextColor(palette.accentColor)
        window.statusBarColor = palette.toolbarBg
        window.navigationBarColor = palette.bottomBarBg
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = palette.isLightStatusBar
            isAppearanceLightNavigationBars = palette.isLightStatusBar
        }
    }

    private fun escapeSqlIdentifier(name: String): String = "`" + name.replace("`", "``") + "`"

    /** The primary key's columns, in key order; none for a view. */
    private fun primaryKeyColumns(database: SQLiteDatabase, table: String): List<String> =
        runCatching {
            database.rawQuery("PRAGMA table_info(${escapeSqlIdentifier(table)})", null).use { c ->
                val name = c.getColumnIndexOrThrow("name")
                val pk = c.getColumnIndexOrThrow("pk")
                val keys = mutableListOf<Pair<Int, String>>()
                while (c.moveToNext()) {
                    if (c.getInt(pk) > 0) keys.add(c.getInt(pk) to c.getString(name))
                }
                keys.sortedBy { it.first }.map { it.second }
            }
        }.getOrDefault(emptyList())

    /** A key cell as it is stored, to match it exactly in a WHERE. */
    private fun keyValue(c: Cursor, i: Int): Any? = when (c.getType(i)) {
        Cursor.FIELD_TYPE_NULL -> null
        Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
        Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
        Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
        else -> c.getString(i)
    }

    private fun initDatabaseAsync(path: Path?, externalUri: Uri?) {
        pbLoading.visibility = View.VISIBLE
        tvEmpty.visibility = View.GONE

        initJob?.cancel()
        initJob = lifecycleScope.launch(Dispatchers.IO) {
            try {
                closeAndCleanupDb()
                val dir = File(cacheDir, "sqlite/${System.currentTimeMillis()}")
                workDir = dir
                val dbFile: File = when {
                    // With root an app's database in /data/data comes with its -wal and -shm.
                    path != null -> SqliteWorkingCopy.copyIn(path, dir)
                    externalUri != null -> {
                        dir.mkdirs()
                        File(dir, "database.db").also { file ->
                            val input = contentResolver.openInputStream(externalUri)
                                ?: throw IllegalStateException("Cannot open URI stream")
                            input.use { FileOutputStream(file).use { output -> input.copyTo(output, 65536) } }
                        }
                    }
                    else -> throw IllegalStateException("No database source")
                }
                workFile = dbFile
                journalHeader = SqliteWorkingCopy.readJournalHeader(dbFile)

                val openedDb = openWorkingCopy(dbFile)
                if (!isActive || isDestroyed || isFinishing) {
                    runCatching { openedDb.close() }
                    closeAndCleanupDb()
                    return@launch
                }
                db = openedDb
                val tables = queryTables(openedDb)

                withContext(Dispatchers.Main) {
                    if (!isUiAlive) return@withContext
                    pbLoading.visibility = View.GONE
                    if (tables.isEmpty()) {
                        tvEmpty.text = getString(R.string.om_sqlite_no_tables)
                        tvEmpty.visibility = View.VISIBLE
                        return@withContext
                    }

                    val spinnerTextColor = if (palette.isDark && !palette.isAmoled) Color.WHITE else palette.textPrimary
                    val adapter = object : ArrayAdapter<String>(
                        this@SqliteViewerActivity,
                        android.R.layout.simple_spinner_dropdown_item,
                        tables
                    ) {
                        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                            return super.getView(position, convertView, parent).apply {
                                (this as? TextView)?.setTextColor(spinnerTextColor)
                            }
                        }

                        override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                            return super.getDropDownView(position, convertView, parent).apply {
                                if (!palette.isDark || palette.isAmoled) {
                                    setBackgroundColor(palette.dialogBg)
                                }
                                (this as? TextView)?.setTextColor(spinnerTextColor)
                            }
                        }
                    }
                    spnTables.adapter = adapter
                    spnTables.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                            currentTable = tables[position]
                            currentPage = 1
                            loadTableData()
                        }

                        override fun onNothingSelected(parent: AdapterView<*>?) {}
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    if (!isUiAlive) return@withContext
                    pbLoading.visibility = View.GONE
                    Toast.makeText(
                        this@SqliteViewerActivity,
                        getString(R.string.om_sqlite_open_error_format, e.message ?: ""),
                        Toast.LENGTH_LONG
                    ).show()
                    finish()
                }
            }
        }
        initJob?.invokeOnCompletion {
            if (isDestroyed) closeAndCleanupDb()
        }
    }

    /**
     * Read-write only when it can be saved back; never adds android_metadata to someone's
     * database (NO_LOCALIZED_COLLATORS).
     */
    private fun openWorkingCopy(file: File): SQLiteDatabase {
        val flags = if (sourcePath != null) {
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS
        } else {
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
        }
        return SQLiteDatabase.openDatabase(file.absolutePath, null, flags)
    }

    private fun queryTables(database: SQLiteDatabase): List<String> {
        val list = mutableListOf<String>()
        val cursor = database.rawQuery(
            "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name",
            null
        )
        cursor?.use {
            while (it.moveToNext()) {
                list.add(it.getString(0))
            }
        }
        return list
    }

    private fun loadTableData() {
        val database = db ?: return
        if (currentTable.isEmpty()) return

        val previousJob = loadJob
        previousJob?.cancel()

        tableData.removeAllViews()
        pbLoading.visibility = View.VISIBLE
        tvEmpty.visibility = View.GONE

        val tableToQuery = currentTable
        val pageToQuery = currentPage

        loadJob = lifecycleScope.launch(Dispatchers.IO) {
            previousJob?.join()
            if (!isActive || !database.isOpen) return@launch
            try {
                val escapedTable = escapeSqlIdentifier(tableToQuery)
                var rowCount = 0

                val countCursor = database.rawQuery("SELECT COUNT(*) FROM $escapedTable", null)
                countCursor.use {
                    if (it.moveToFirst()) {
                        rowCount = it.getInt(0)
                    }
                }

                val offset = (pageToQuery - 1) * pageSize
                val limit = "LIMIT $pageSize OFFSET $offset"
                // The rowid says which row a changed cell belongs to. A WITHOUT ROWID table has
                // none: its primary key says it (Telegram a584: such a table could only be
                // viewed). A view has neither and is only shown.
                var keyNames: List<String> = if (sourcePath != null) listOf("rowid") else emptyList()
                var keyColumns: List<String> = keyNames
                val cursor = if (keyColumns.isNotEmpty()) {
                    try {
                        database.rawQuery("SELECT rowid, * FROM $escapedTable $limit", null)
                    } catch (e: android.database.sqlite.SQLiteException) {
                        keyNames = primaryKeyColumns(database, tableToQuery)
                        keyColumns = keyNames.map { escapeSqlIdentifier(it) }
                        val keys = keyColumns.joinToString("") { "$it, " }
                        database.rawQuery("SELECT $keys* FROM $escapedTable $limit", null)
                    }
                } else {
                    database.rawQuery("SELECT * FROM $escapedTable $limit", null)
                }

                val colNames = mutableListOf<String>()
                val rowsData = mutableListOf<List<Cell>>()
                val rowKeys = if (keyColumns.isNotEmpty()) mutableListOf<RowKey>() else null
                val first = keyColumns.size

                cursor.use { c ->
                    colNames.addAll(c.columnNames.drop(first))
                    while (isActive && c.moveToNext()) {
                        if (rowKeys != null) {
                            val values = Array(first) { keyValue(c, it) }
                            val label = keyNames.indices.joinToString(", ") { i ->
                                val v = values[i]
                                val text = if (v is ByteArray) "<blob>" else v.toString()
                                if (keyNames[i] == "rowid") "rowid $text" else "${keyNames[i]} = ${text.take(40)}"
                            }
                            rowKeys.add(RowKey(keyColumns, values, label))
                        }
                        val row = mutableListOf<Cell>()
                        for (i in first until c.columnCount) {
                            val type = runCatching { c.getType(i) }.getOrDefault(Cursor.FIELD_TYPE_STRING)
                            val value = when (type) {
                                Cursor.FIELD_TYPE_NULL -> "<null>"
                                Cursor.FIELD_TYPE_BLOB -> "<blob ${runCatching { c.getBlob(i).size }.getOrDefault(0)} B>"
                                else -> try {
                                    c.getString(i) ?: "<null>"
                                } catch (e: Exception) {
                                    "<blob>"
                                }
                            }
                            row.add(Cell(value, type))
                        }
                        rowsData.add(row)
                    }
                }
                if (!isActive) return@launch

                val totalPages = ((rowCount + pageSize - 1) / pageSize).coerceAtLeast(1)
                val pageData = TablePageData(colNames, rowsData, rowKeys, rowCount, pageToQuery, totalPages)

                withContext(Dispatchers.Main) {
                    if (!isUiAlive) return@withContext
                    renderTableData(pageData)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    if (!isUiAlive) return@withContext
                    pbLoading.visibility = View.GONE
                    Toast.makeText(
                        this@SqliteViewerActivity,
                        getString(R.string.om_sqlite_query_error_format, e.message ?: ""),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
        loadJob?.invokeOnCompletion {
            if (isDestroyed) closeAndCleanupDb()
        }
    }

    private fun renderTableData(data: TablePageData) {
        totalRows = data.totalRows
        tvTableInfo.text = getString(R.string.om_sqlite_table_info_format, data.totalRows, data.columnNames.size)
        tvPageInfo.text = getString(R.string.om_sqlite_page_info_format, data.page, data.totalPages)
        btnPrevPage.isEnabled = data.page > 1
        btnNextPage.isEnabled = data.page < data.totalPages

        pbLoading.visibility = View.GONE

        if (data.totalRows == 0 || data.rows.isEmpty()) {
            tvEmpty.visibility = View.VISIBLE
            return
        }

        val density = resources.displayMetrics.density
        val padH = (12 * density).toInt()
        val padV = (10 * density).toInt()

        val isDefaultDark = palette.isDark && !palette.isAmoled
        val headerBg = when {
            palette.isAmoled -> 0xFF121212.toInt()
            !palette.isDark -> 0xFFE8ECF2.toInt()
            else -> Color.parseColor("#333333")
        }
        val headerText = if (isDefaultDark) Color.parseColor("#2196F3") else palette.accentColor
        val evenBg = when {
            palette.isAmoled -> 0xFF080808.toInt()
            !palette.isDark -> 0xFFFFFFFF.toInt()
            else -> Color.parseColor("#242424")
        }
        val oddBg = when {
            palette.isAmoled -> 0xFF000000.toInt()
            !palette.isDark -> 0xFFF4F6F9.toInt()
            else -> Color.parseColor("#1E1E1E")
        }
        val nullTextColor = if (isDefaultDark) Color.parseColor("#777777") else palette.textSecondary
        val cellTextColor = if (isDefaultDark) Color.WHITE else palette.textPrimary

        val headerRow = TableRow(this).apply {
            setBackgroundColor(headerBg)
        }
        for (name in data.columnNames) {
            val tv = TextView(this).apply {
                text = name
                setTextColor(headerText)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setPadding(padH, padV, padH, padV)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            }
            headerRow.addView(tv)
        }
        tableData.addView(headerRow)

        for ((rowIndex, rowData) in data.rows.withIndex()) {
            val row = TableRow(this).apply {
                setBackgroundColor(if (rowIndex % 2 == 0) evenBg else oddBg)
            }
            val rowId = data.rowKeys?.getOrNull(rowIndex)
            for ((columnIndex, cell) in rowData.withIndex()) {
                val isPlain = cell.type == Cursor.FIELD_TYPE_NULL || cell.type == Cursor.FIELD_TYPE_BLOB
                val tv = TextView(this).apply {
                    text = cell.text
                    setTextColor(if (isPlain) nullTextColor else cellTextColor)
                    textSize = 12f
                    setPadding(padH, padV, padH, padV)
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    maxLines = 3
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    maxWidth = (280 * density).toInt()
                    setOnClickListener {
                        onCellClicked(data.columnNames[columnIndex], rowId, cell)
                    }
                }
                row.addView(tv)
            }
            tableData.addView(row)
        }
    }

    /** MT Manager's table editor: a tap on a cell edits it (or makes it NULL). */
    private fun onCellClicked(column: String, rowId: RowKey?, cell: Cell) {
        val table = currentTable
        if (sourcePath == null || rowId == null || cell.type == Cursor.FIELD_TYPE_BLOB) {
            showCellValue(column, cell)
            return
        }
        val editText = EditText(this).apply {
            setText(if (cell.type == Cursor.FIELD_TYPE_NULL) "" else cell.text)
            // Like MT: the old value is selected, so typing replaces it.
            selectAll()
            setPadding(40, 30, 40, 30)
            textSize = 14f
            if (palette.isDark) setTextColor(Color.WHITE) else setTextColor(palette.textPrimary)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.om_sqlite_edit_cell_title, column, rowId.label))
            .setView(editText)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                updateCell(table, column, rowId, editText.text.toString())
            }
            .setNeutralButton(R.string.om_sqlite_set_null) { _, _ -> updateCell(table, column, rowId, null) }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        editText.requestFocus()
    }

    private fun showCellValue(column: String, cell: Cell) {
        val message = when {
            sourcePath == null -> R.string.om_sqlite_read_only_source
            cell.type == Cursor.FIELD_TYPE_BLOB -> R.string.om_sqlite_blob_read_only
            else -> R.string.om_sqlite_table_read_only
        }
        val view = TextView(this).apply {
            text = cell.text
            setTextIsSelectable(true)
            setPadding(60, 30, 60, 0)
            textSize = 14f
            if (palette.isDark) setTextColor(Color.WHITE) else setTextColor(palette.textPrimary)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(column)
            .setView(view)
            .setMessage(message)
            .setPositiveButton(R.string.close, null)
            .show()
    }

    private fun updateCell(table: String, column: String, rowId: RowKey, value: String?) {
        val database = db ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            val error = runCatching {
                val where = rowId.columns.joinToString(" AND ") { "$it = ?" }
                val sql = "UPDATE ${escapeSqlIdentifier(table)} SET ${escapeSqlIdentifier(column)} = ? WHERE $where"
                // Bound as text: the column's affinity turns "42" back into an integer.
                database.execSQL(sql, arrayOf<Any?>(value, *rowId.values))
            }.exceptionOrNull()
            withContext(Dispatchers.Main) {
                if (!isUiAlive) return@withContext
                if (error != null) {
                    if (error is CancellationException) throw error
                    Toast.makeText(
                        this@SqliteViewerActivity,
                        getString(R.string.om_sqlite_update_error_format, error.message ?: ""),
                        Toast.LENGTH_LONG
                    ).show()
                    return@withContext
                }
                isModified = true
                updateSaveAction()
                loadTableData()
            }
        }
    }

    /**
     * Writes the copy back over the database: its -wal merged in first, the journal mode it had,
     * and then the owner, group, mode (660 when unknown) and SELinux context of the original, so
     * the app it belongs to still opens it.
     */
    private fun saveDatabase(onSaved: (() -> Unit)?) {
        val target = sourcePath ?: return
        val file = workFile ?: return
        if (isSaving) return
        isSaving = true
        updateSaveAction()
        pbLoading.visibility = View.VISIBLE
        lifecycleScope.launch(Dispatchers.IO) {
            loadJob?.join()
            val error = runCatching {
                synchronized(this@SqliteViewerActivity) {
                    db?.let { database ->
                        runCatching {
                            database.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
                        }
                        database.close()
                    }
                    db = null
                }
                // Closing merged the -wal; one still holding pages would mean writes left behind.
                val wal = File(file.path + "-wal")
                check(!wal.exists() || wal.length() == 0L) { "-wal not merged" }
                for (suffix in listOf("-wal", "-shm")) File(file.path + suffix).delete()
                SqliteWorkingCopy.writeJournalHeader(file, journalHeader)
                val ownership = SqliteWorkingCopy.readOwnership(target)
                SqliteWorkingCopy.copyOut(file, target, ownership)
            }.exceptionOrNull()
            val reopened = runCatching { openWorkingCopy(file) }.getOrNull()
            withContext(Dispatchers.Main) {
                isSaving = false
                if (!isUiAlive) {
                    runCatching { reopened?.close() }
                    return@withContext
                }
                db = reopened
                pbLoading.visibility = View.GONE
                if (error != null) {
                    Toast.makeText(
                        this@SqliteViewerActivity,
                        getString(R.string.om_sqlite_save_error_format, error.message ?: error.javaClass.simpleName),
                        Toast.LENGTH_LONG
                    ).show()
                    updateSaveAction()
                    return@withContext
                }
                isModified = false
                updateSaveAction()
                Toast.makeText(this@SqliteViewerActivity, R.string.om_sqlite_saved, Toast.LENGTH_SHORT).show()
                if (onSaved != null) onSaved() else loadTableData()
            }
        }
    }

    @Synchronized
    private fun closeAndCleanupDb() {
        runCatching { db?.close() }
        db = null
        workDir?.deleteRecursively()
        workDir = null
        workFile = null
    }

    override fun onDestroy() {
        super.onDestroy()
        initJob?.cancel()
        loadJob?.cancel()
        if ((initJob?.isActive != true) && (loadJob?.isActive != true)) {
            closeAndCleanupDb()
        }
    }

    companion object {
        fun start(context: Context, path: Path) {
            val intent = Intent(context, SqliteViewerActivity::class.java).apply {
                extraPath = path
            }
            context.startActivity(intent)
        }
    }
}
