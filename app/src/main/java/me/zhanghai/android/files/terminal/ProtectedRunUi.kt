/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import java8.nio.file.Path
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.filelist.ElfInspector
import me.zhanghai.android.files.filelist.ScriptRunnerHelper
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.provider.root.DeadManProtectionManager
import me.zhanghai.android.files.util.dpToDimensionPixelSize
import java.io.File

/**
 * What the user sees of a protected run: a launcher with one button and one switch, and a
 * traffic-light card when it ends (plain words first, the technical details folded away).
 */
object ProtectedRunUi {

    private const val TAG = "OMProtectedRun"

    private const val GREEN = 0xFF2DA44E.toInt()
    private const val YELLOW = 0xFFD29922.toInt()
    private const val RED = 0xFFE5534B.toInt()

    private fun Activity.dp(v: Int) = dpToDimensionPixelSize(v)

    private fun color(light: ProtectedRun.Light) = when (light) {
        ProtectedRun.Light.GREEN -> GREEN
        ProtectedRun.Light.YELLOW -> YELLOW
        ProtectedRun.Light.RED -> RED
    }

    /**
     * Tapping an ELF binary: "Run protected" and "Block internet for this file", nothing else on
     * the way (More options opens the full file and audit screen).
     */
    fun showLauncher(activity: Activity, path: Path, moreOptions: () -> Unit) {
        val source = if (path.isLinuxPath) path.toFile().absolutePath else path.toString()
        val name = File(source).name
        val elf = runCatching { ElfInspector.inspect(path) }.getOrNull()
        // "x86_64 (64-bit)" -> "x86_64": the subtitle puts it in parentheses itself.
        val arch = elf?.machineArch?.substringBefore(" (")
        val library = elf != null && isSharedLibrary(elf, name)
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(24), activity.dp(4), activity.dp(24), 0)
        }
        box.addView(TextView(activity).apply {
            text = when {
                elf == null -> activity.getString(R.string.om_prun_subtitle_unknown)
                !elf.isAbiCompatible -> activity.getString(R.string.om_prun_incompatible, arch)
                library -> activity.getString(R.string.om_prun_library)
                else -> activity.getString(R.string.om_prun_subtitle, arch)
            }
            if (elf != null && !elf.isAbiCompatible) setTextColor(RED) else if (library) setTextColor(YELLOW)
            alpha = if (elf?.isAbiCompatible == false || library) 1f else 0.75f
            textSize = 13f
        })
        val switch = SwitchMaterial(activity).apply {
            isChecked = ProtectedRun.isBlockNet(activity, source)
            setOnCheckedChangeListener { _, checked -> ProtectedRun.setBlockNet(activity, source, checked) }
        }
        var dialog: androidx.appcompat.app.AlertDialog? = null
        box.addView(MaterialButton(activity).apply {
            setText(R.string.om_prun_run)
            textSize = 16f
            setIconResource(R.drawable.ic_play_arrow_24dp)
            // A library has no entry point: the linker would only abort with "Could not find a PHDR".
            isEnabled = !library
            minHeight = activity.dp(56)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = activity.dp(16) }
            setOnClickListener {
                dialog?.dismiss()
                launch(activity, path, switch.isChecked)
            }
        })
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = activity.dp(56)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = activity.dp(8) }
            setOnClickListener { switch.toggle() }
        }
        row.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(activity).apply {
                setText(R.string.om_prun_block_net)
                textSize = 15f
            })
            addView(TextView(activity).apply {
                setText(R.string.om_prun_block_net_hint)
                textSize = 12f
                alpha = 0.7f
            })
        })
        row.addView(switch)
        box.addView(row)
        box.addView(TextView(activity).apply {
            setText(R.string.om_prun_hint)
            textSize = 12f
            alpha = 0.7f
            setPadding(0, activity.dp(8), 0, activity.dp(4))
        })
        dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(name)
            .setView(ScrollView(activity).apply { addView(box) })
            .setNeutralButton(R.string.om_prun_more) { _, _ -> moreOptions() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        if (BuildConfig.DEBUG) Log.i(TAG, "Launcher shown for $name arch=${elf?.machineArch} library=$library blockNet=${switch.isChecked}")
    }

    /**
     * A shared library (.so): ET_DYN with no program interpreter. Android executables are ET_DYN
     * too (PIE), but they always name /system/bin/linker64 as PT_INTERP.
     */
    private fun isSharedLibrary(elf: me.zhanghai.android.files.filelist.ElfAuditReport, name: String): Boolean =
        elf.isPie && elf.interpreter == null && (name.endsWith(".so") || ".so." in name)

    /** The signal that ended it, from a shell exit code (128 + signal), or null. */
    private fun signalOf(code: Int?): Int? = code?.takeIf { it in 129..192 }?.minus(128)

    /** Copies the binary to its run folder and runs it protected in the terminal. */
    fun launch(activity: Activity, path: Path, blockNet: Boolean, args: String = "") {
        val source = if (path.isLinuxPath) path.toFile().absolutePath else path.toString()
        val root = ScriptRunnerHelper.willRunAsRoot(activity)
        // Without root the binary is loaded by the system linker from the app's cache.
        val linker = if (root) null else runCatching { ElfInspector.inspect(path) }.getOrNull()?.let { elf ->
            when {
                !elf.isDynamic -> null
                elf.is64Bit && File("/system/bin/linker64").exists() -> "/system/bin/linker64"
                !elf.is64Bit && File("/system/bin/linker").exists() -> "/system/bin/linker"
                else -> null
            }
        }
        val (command, _) = ProtectedRun.command(
            activity, source, root, blockNet, linker,
            deadMan = DeadManProtectionManager.isDeadManProtectionActive(activity),
            dfroot = DeadManProtectionManager.isDfrootProtectionActive(activity),
            args = args
        ) ?: run {
            Toast.makeText(activity, R.string.om_prun_unavailable, Toast.LENGTH_LONG).show()
            return
        }
        if (BuildConfig.DEBUG) Log.i(TAG, "Run ${File(source).name} root=$root blockNet=$blockNet linker=$linker")
        activity.startActivity(
            TerminalActivity.createIntent(
                activity,
                path = File(source).parent ?: "/",
                command = command,
                forceRoot = root,
                forceTermex = false,
                activeScriptPath = source
            )
        )
    }

    /** The traffic-light card of a protected run; it follows the run live until it ends. */
    fun showReport(activity: Activity, run: ProtectedRun.Run) {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(20), activity.dp(16), activity.dp(20), activity.dp(8))
        }
        val handler = Handler(Looper.getMainLooper())
        var dialog: androidx.appcompat.app.AlertDialog? = null
        var techOpen = false
        var lastSize = -1L
        lateinit var refresh: () -> Unit
        refresh = refresh@{
            if (activity.isFinishing || activity.isDestroyed) return@refresh
            val size = run.report.length()
            val report = ProtectedRun.read(run.report)
            if (size != lastSize) {
                lastSize = size
                render(activity, box, run, report, techOpen) { techOpen = it }
            }
            if (!report.finished && dialog?.isShowing != false) handler.postDelayed({ refresh() }, 1000)
        }
        refresh()
        dialog = MaterialAlertDialogBuilder(activity)
            .setView(ScrollView(activity).apply { addView(box) })
            .setPositiveButton(android.R.string.ok, null)
            .setOnDismissListener { handler.removeCallbacksAndMessages(null) }
            .show()
    }

    private fun render(
        activity: Activity,
        box: LinearLayout,
        run: ProtectedRun.Run,
        report: ProtectedRun.Report,
        techOpen: Boolean,
        onTech: (Boolean) -> Unit
    ) {
        box.removeAllViews()
        val light = ProtectedRun.light(report)
        val lines = ProtectedRun.humanLines(activity, report)
        if (BuildConfig.DEBUG) {
            Log.i(TAG, "Report ${run.name} light=$light signal=${signalOf(report.exitCode)} finished=${report.finished} exit=${report.exitCode} " +
                "kinds=${report.findings.map { it.kind }.distinct()} lines=${lines.map { it.second }}")
        }
        // The card: a big colored dot, a two-word title and what it means.
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(16), activity.dp(16), activity.dp(16), activity.dp(16))
            background = GradientDrawable().apply {
                cornerRadius = activity.dp(16).toFloat()
                setColor(color(light) and 0x00FFFFFF or 0x26000000)
                setStroke(activity.dp(2), color(light))
            }
        }
        card.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(View(activity).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color(light))
                }
                layoutParams = LinearLayout.LayoutParams(activity.dp(22), activity.dp(22)).apply { marginEnd = activity.dp(12) }
            })
            addView(TextView(activity).apply {
                setText(
                    when (light) {
                        ProtectedRun.Light.GREEN ->
                            if (signalOf(report.exitCode) != null) R.string.om_prun_green_failed_title else R.string.om_prun_green_title
                        ProtectedRun.Light.YELLOW -> R.string.om_prun_yellow_title
                        ProtectedRun.Light.RED -> R.string.om_prun_red_title
                    }
                )
                textSize = 22f
                setTypeface(typeface, Typeface.BOLD)
            })
        })
        card.addView(TextView(activity).apply {
            text = run.name
            textSize = 13f
            alpha = 0.7f
            setPadding(0, activity.dp(4), 0, activity.dp(8))
        })
        if (lines.isEmpty()) {
            card.addView(TextView(activity).apply {
                setText(R.string.om_prun_green_body)
                textSize = 15f
            })
        }
        for ((lineLight, text) in lines) {
            card.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, activity.dp(4), 0, activity.dp(4))
                addView(TextView(activity).apply {
                    this.text = "●"
                    setTextColor(color(lineLight))
                    textSize = 15f
                    setPadding(0, 0, activity.dp(8), 0)
                })
                addView(TextView(activity).apply {
                    this.text = text
                    textSize = 15f
                    if (lineLight == ProtectedRun.Light.RED) setTypeface(typeface, Typeface.BOLD)
                })
            })
        }
        card.addView(TextView(activity).apply {
            text = when (val code = report.exitCode) {
                null -> activity.getString(R.string.om_prun_running)
                126, 127 -> activity.getString(R.string.om_prun_not_started, code)
                else -> signalOf(code)?.let { activity.getString(R.string.om_prun_crashed, it, code) }
                    ?: activity.getString(R.string.om_prun_exit, code)
            }
            textSize = 12f
            alpha = 0.7f
            setPadding(0, activity.dp(10), 0, 0)
        })
        box.addView(card)

        // Technical details, folded: syscalls, resolved paths, ELF header and symbols.
        val tech = TextView(activity).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
            visibility = if (techOpen) View.VISIBLE else View.GONE
            setPadding(0, activity.dp(8), 0, 0)
            text = technicalText(activity, run, report)
        }
        box.addView(TextView(activity).apply {
            text = (if (techOpen) "▾ " else "▸ ") + activity.getString(R.string.om_prun_tech)
            textSize = 14f
            minHeight = activity.dp(48)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, activity.dp(8), 0, 0)
            setOnClickListener {
                val open = tech.visibility != View.VISIBLE
                tech.visibility = if (open) View.VISIBLE else View.GONE
                text = (if (open) "▾ " else "▸ ") + activity.getString(R.string.om_prun_tech)
                onTech(open)
            }
        })
        box.addView(tech)
    }

    private fun technicalText(activity: Activity, run: ProtectedRun.Run, report: ProtectedRun.Report): String = buildString {
        appendLine(activity.getString(R.string.om_prun_tech_calls))
        val lines = ProtectedRun.technicalLines(report)
        if (lines.isEmpty()) appendLine("—") else lines.forEach { appendLine(it) }
        report.counts?.takeIf { it.isNotEmpty() }?.let { counts ->
            appendLine(counts.entries.joinToString(", ") { "${it.key}=${it.value}" })
        }
        appendLine()
        appendLine(activity.getString(R.string.om_prun_tech_elf))
        val elf = runCatching { ElfInspector.inspect(java8.nio.file.Paths.get(run.source)) }.getOrNull()
        if (elf == null) {
            appendLine("—")
        } else {
            appendLine("${elf.machineArch} · " +
                "${if (elf.isPie) "PIE" else "EXEC"} · ${if (elf.isDynamic) "dynamic" else "static"}" +
                (if (elf.isStripped) " · stripped" else "") + (if (elf.isPacked) " · packed" else "") +
                (if (elf.hasRwxSegment) " · RWX" else ""))
            elf.interpreter?.let { appendLine("interp: $it") }
            // The strings scan also finds the library's own SONAME: that is not a dependency.
            val needed = elf.neededLibraries - File(run.source).name
            if (needed.isNotEmpty()) appendLine("needed: ${needed.joinToString(", ")}")
            if (elf.directSyscallsCount > 0) appendLine("svc/syscall: ${elf.directSyscallsCount}")
            elf.findings.forEach { appendLine("${it.symbol} — ${it.description}") }
        }
        appendLine()
        append(run.source)
    }
}
