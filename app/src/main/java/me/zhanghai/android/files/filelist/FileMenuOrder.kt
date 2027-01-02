/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.IdRes
import androidx.annotation.StringRes
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.util.valueCompat

/**
 * The places of the menu of a file (long press), in the order in which they come (#91). The names
 * are stored: they are not to be changed.
 */
enum class FileMenuOrder(
    @StringRes private val titleRes: Int,
    @DrawableRes private val iconRes: Int,
    /** Of one file and of several: only one of them is seen. */
    @IdRes private vararg val viewIds: Int
) {
    COPY(R.string.om_mt_action_copy, R.drawable.copy_icon_control_normal_24dp, R.id.btnCopy),
    MOVE(R.string.om_mt_action_move, R.drawable.cut_icon_control_normal_24dp, R.id.btnMove),
    DELETE(R.string.om_action_delete, R.drawable.delete_icon_control_normal_24dp, R.id.btnDelete),
    RENAME(R.string.om_action_rename, R.drawable.edit_icon, R.id.btnRename),
    TOOLS(R.string.om_nav_tools, R.drawable.ic_mt_tools, R.id.btnTools),
    COMPRESS(R.string.om_action_compress, R.drawable.file_archive_icon, R.id.btnCompress),
    PROPERTIES(R.string.om_action_properties, R.drawable.information_icon_white_24dp, R.id.btnProperties),
    SHARE(R.string.om_action_share, R.drawable.ic_mt_share, R.id.btnShare),
    OPEN_WITH(R.string.om_mt_open_with, R.drawable.check_icon_control_normal_24dp, R.id.btnOpenWith),
    BOOKMARK(R.string.om_action_add_bookmark, R.drawable.bookmark_icon_white_24dp, R.id.btnAddBookmark),
    PIN(R.string.om_action_pin_folder, R.drawable.ic_push_pin_24dp, R.id.btnPinFolder),
    PERMISSIONS(R.string.om_tool_permissions, R.drawable.lock_icon_white_24dp, R.id.btnPermissions, R.id.btnCompare);

    companion object {
        /** What is stored, with the places that it does not name at the end and without repeating. */
        fun parse(stored: String): List<FileMenuOrder> =
            (stored.split(',').mapNotNull { name -> entries.find { it.name == name } } + entries).distinct()

        /** Nothing for the usual order, so that it follows the one of later versions. */
        fun format(order: List<FileMenuOrder>): String =
            if (order == entries.toList()) "" else order.joinToString(",") { it.name }

        /** Puts the buttons of the menu, two in each row, in the order that was chosen. */
        fun applyTo(menu: View) {
            val order = parse(Settings.FILE_MENU_ORDER.valueCompat)
            if (order == entries.toList()) return
            val views = entries.associateWith { item -> item.viewIds.map { menu.findViewById<View>(it) } }
            val rows = entries.map { views.getValue(it).first().parent as LinearLayout }.distinct()
            rows.forEach { it.removeAllViews() }
            order.forEachIndexed { index, item ->
                val row = rows[index * rows.size / entries.size]
                views.getValue(item).forEach { row.addView(it) }
            }
        }

        fun showDialog(context: Context) {
            val items = parse(Settings.FILE_MENU_ORDER.valueCompat).toMutableList()
            val adapter = Adapter(items)
            val list = RecyclerView(context).apply {
                layoutManager = LinearLayoutManager(context)
                this.adapter = adapter
            }
            ItemTouchHelper(Mover(adapter)).attachToRecyclerView(list)
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.settings_sort_file_menu_title)
                .setView(list)
                .setPositiveButton(android.R.string.ok) { _, _ -> Settings.FILE_MENU_ORDER.putValue(format(items)) }
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.reset) { _, _ -> Settings.FILE_MENU_ORDER.putValue("") }
                .show()
        }
    }

    private class Holder(view: View) : RecyclerView.ViewHolder(view)

    private class Adapter(private val items: MutableList<FileMenuOrder>) : RecyclerView.Adapter<Holder>() {
        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_dialog_action_with_icon, parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            val color = OpenManagerPalette.from(holder.itemView.context).textPrimary
            holder.itemView.findViewById<ImageView>(R.id.ivActionIcon).apply {
                setImageResource(item.iconRes)
                setColorFilter(color)
            }
            holder.itemView.findViewById<TextView>(R.id.tvActionTitle).apply {
                setText(item.titleRes)
                setTextColor(color)
            }
        }

        fun move(from: Int, to: Int) {
            items.add(to, items.removeAt(from))
            notifyItemMoved(from, to)
        }
    }

    private class Mover(private val adapter: Adapter) :
        ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder
        ): Boolean {
            adapter.move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
    }
}
