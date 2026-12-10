/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.content.Context
import android.graphics.Typeface
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R

/**
 * The smali grammar sheet MT and NP Manager have (Valknut_077's request): every instruction with
 * its operands and what it does, searchable; a tap writes the instruction at the cursor. The
 * instruction texts are the Dalvik reference's own English, as in those apps.
 */
object SmaliReference {
    data class Entry(val syntax: String, val description: String) {
        val opcode: String get() = syntax.substringBefore(' ')
    }

    val ENTRIES: List<Entry> = listOf(
        Entry("nop", "No operation."),
        Entry("move vA, vB", "Moves the content of vB into vA (both in the first 16 registers)."),
        Entry("move/from16 vAA, vBBBB", "Moves vBBBB (64k registers) into vAA (256 registers)."),
        Entry("move/16 vAAAA, vBBBB", "Moves vBBBB into vAAAA (both in 64k registers)."),
        Entry("move-wide vA, vB", "Moves a long/double register pair from vB into vA."),
        Entry("move-wide/from16 vAA, vBBBB", "Moves a long/double register pair; source in 64k registers."),
        Entry("move-wide/16 vAAAA, vBBBB", "Moves a long/double register pair; both in 64k registers."),
        Entry("move-object vA, vB", "Moves an object reference from vB into vA."),
        Entry("move-object/from16 vAA, vBBBB", "Moves an object reference; source in 64k registers."),
        Entry("move-object/16 vAAAA, vBBBB", "Moves an object reference; both in 64k registers."),
        Entry("move-result vAA", "Stores the int/float result of the previous invoke in vAA."),
        Entry("move-result-wide vAA", "Stores the long/double result of the previous invoke in vAA, vAA+1."),
        Entry("move-result-object vAA", "Stores the object result of the previous invoke or filled-new-array in vAA."),
        Entry("move-exception vAA", "Stores the exception just caught in vAA (first instruction of a handler)."),
        Entry("return-void", "Returns from a void method."),
        Entry("return vAA", "Returns the int/float value in vAA."),
        Entry("return-wide vAA", "Returns the long/double value in vAA, vAA+1."),
        Entry("return-object vAA", "Returns the object reference in vAA."),
        Entry("const/4 vA, #+B", "Puts a 4-bit signed literal (-8..7) into vA."),
        Entry("const/16 vAA, #+BBBB", "Puts a 16-bit signed literal into vAA."),
        Entry("const vAA, #+BBBBBBBB", "Puts a 32-bit literal into vAA."),
        Entry("const/high16 vAA, #+BBBB0000", "Puts a literal whose low 16 bits are zero into vAA (floats)."),
        Entry("const-wide/16 vAA, #+BBBB", "Puts a 16-bit literal, extended to 64 bits, into vAA, vAA+1."),
        Entry("const-wide/32 vAA, #+BBBBBBBB", "Puts a 32-bit literal, extended to 64 bits, into vAA, vAA+1."),
        Entry("const-wide vAA, #+BBBBBBBBBBBBBBBB", "Puts a 64-bit literal into vAA, vAA+1."),
        Entry("const-wide/high16 vAA, #+BBBB000000000000", "Puts a 64-bit literal with only the top 16 bits set (doubles)."),
        Entry("const-string vAA, \"string\"", "Puts a reference to the string into vAA."),
        Entry("const-string/jumbo vAA, \"string\"", "Same as const-string, for string indexes above 65535."),
        Entry("const-class vAA, Lpkg/Cls;", "Puts a reference to the class object into vAA."),
        Entry("monitor-enter vAA", "Acquires the monitor of the object in vAA (synchronized)."),
        Entry("monitor-exit vAA", "Releases the monitor of the object in vAA."),
        Entry("check-cast vAA, Lpkg/Cls;", "Throws ClassCastException unless vAA is null or of that type."),
        Entry("instance-of vA, vB, Lpkg/Cls;", "vA = 1 if vB is an instance of the type, else 0."),
        Entry("array-length vA, vB", "vA = length of the array in vB."),
        Entry("new-instance vAA, Lpkg/Cls;", "Creates a new, not yet constructed instance (call <init> next)."),
        Entry("new-array vA, vB, [type", "Creates an array of the type with vB elements into vA."),
        Entry("filled-new-array {vC, vD, …}, [type", "Creates an array filled with the registers (result: move-result-object)."),
        Entry("filled-new-array/range {vCCCC .. vNNNN}, [type", "Same as filled-new-array, with a range of registers."),
        Entry("fill-array-data vAA, :array_0", "Fills the array in vAA with the .array-data table at the label."),
        Entry("throw vAA", "Throws the exception in vAA."),
        Entry("goto :goto_0", "Jumps to the label (8-bit offset)."),
        Entry("goto/16 :goto_0", "Jumps to the label (16-bit offset)."),
        Entry("goto/32 :goto_0", "Jumps to the label (32-bit offset)."),
        Entry("packed-switch vAA, :pswitch_data_0", "Jumps by vAA through a table of consecutive keys."),
        Entry("sparse-switch vAA, :sswitch_data_0", "Jumps by vAA through a table of sorted key/label pairs."),
        Entry("cmpl-float vAA, vBB, vCC", "Compares floats: -1 (less or NaN), 0 or 1 into vAA."),
        Entry("cmpg-float vAA, vBB, vCC", "Compares floats: -1, 0 or 1 (greater or NaN) into vAA."),
        Entry("cmpl-double vAA, vBB, vCC", "Compares doubles: -1 (less or NaN), 0 or 1 into vAA."),
        Entry("cmpg-double vAA, vBB, vCC", "Compares doubles: -1, 0 or 1 (greater or NaN) into vAA."),
        Entry("cmp-long vAA, vBB, vCC", "Compares longs: -1, 0 or 1 into vAA."),
        Entry("if-eq vA, vB, :cond_0", "Jumps if vA == vB."),
        Entry("if-ne vA, vB, :cond_0", "Jumps if vA != vB."),
        Entry("if-lt vA, vB, :cond_0", "Jumps if vA < vB."),
        Entry("if-ge vA, vB, :cond_0", "Jumps if vA >= vB."),
        Entry("if-gt vA, vB, :cond_0", "Jumps if vA > vB."),
        Entry("if-le vA, vB, :cond_0", "Jumps if vA <= vB."),
        Entry("if-eqz vAA, :cond_0", "Jumps if vAA == 0 (false or null)."),
        Entry("if-nez vAA, :cond_0", "Jumps if vAA != 0 (true or not null)."),
        Entry("if-ltz vAA, :cond_0", "Jumps if vAA < 0."),
        Entry("if-gez vAA, :cond_0", "Jumps if vAA >= 0."),
        Entry("if-gtz vAA, :cond_0", "Jumps if vAA > 0."),
        Entry("if-lez vAA, :cond_0", "Jumps if vAA <= 0."),
        Entry("aget vAA, vBB, vCC", "vAA = int/float element vCC of the array vBB."),
        Entry("aget-wide vAA, vBB, vCC", "vAA, vAA+1 = long/double element vCC of the array vBB."),
        Entry("aget-object vAA, vBB, vCC", "vAA = object element vCC of the array vBB."),
        Entry("aget-boolean vAA, vBB, vCC", "vAA = boolean element vCC of the array vBB."),
        Entry("aget-byte vAA, vBB, vCC", "vAA = byte element vCC of the array vBB."),
        Entry("aget-char vAA, vBB, vCC", "vAA = char element vCC of the array vBB."),
        Entry("aget-short vAA, vBB, vCC", "vAA = short element vCC of the array vBB."),
        Entry("aput vAA, vBB, vCC", "Element vCC of the array vBB = vAA (int/float)."),
        Entry("aput-wide vAA, vBB, vCC", "Element vCC of the array vBB = vAA, vAA+1 (long/double)."),
        Entry("aput-object vAA, vBB, vCC", "Element vCC of the array vBB = object vAA."),
        Entry("aput-boolean vAA, vBB, vCC", "Element vCC of the array vBB = boolean vAA."),
        Entry("aput-byte vAA, vBB, vCC", "Element vCC of the array vBB = byte vAA."),
        Entry("aput-char vAA, vBB, vCC", "Element vCC of the array vBB = char vAA."),
        Entry("aput-short vAA, vBB, vCC", "Element vCC of the array vBB = short vAA."),
        Entry("iget vA, vB, Lpkg/Cls;->field:I", "vA = int/float instance field of the object vB."),
        Entry("iget-wide vA, vB, Lpkg/Cls;->field:J", "vA, vA+1 = long/double instance field of vB."),
        Entry("iget-object vA, vB, Lpkg/Cls;->field:Ltype;", "vA = object instance field of vB."),
        Entry("iget-boolean vA, vB, Lpkg/Cls;->field:Z", "vA = boolean instance field of vB."),
        Entry("iget-byte vA, vB, Lpkg/Cls;->field:B", "vA = byte instance field of vB."),
        Entry("iget-char vA, vB, Lpkg/Cls;->field:C", "vA = char instance field of vB."),
        Entry("iget-short vA, vB, Lpkg/Cls;->field:S", "vA = short instance field of vB."),
        Entry("iput vA, vB, Lpkg/Cls;->field:I", "Instance field of vB = vA (int/float)."),
        Entry("iput-wide vA, vB, Lpkg/Cls;->field:J", "Instance field of vB = vA, vA+1 (long/double)."),
        Entry("iput-object vA, vB, Lpkg/Cls;->field:Ltype;", "Instance field of vB = object vA."),
        Entry("iput-boolean vA, vB, Lpkg/Cls;->field:Z", "Instance field of vB = boolean vA."),
        Entry("iput-byte vA, vB, Lpkg/Cls;->field:B", "Instance field of vB = byte vA."),
        Entry("iput-char vA, vB, Lpkg/Cls;->field:C", "Instance field of vB = char vA."),
        Entry("iput-short vA, vB, Lpkg/Cls;->field:S", "Instance field of vB = short vA."),
        Entry("sget vAA, Lpkg/Cls;->field:I", "vAA = int/float static field."),
        Entry("sget-wide vAA, Lpkg/Cls;->field:J", "vAA, vAA+1 = long/double static field."),
        Entry("sget-object vAA, Lpkg/Cls;->field:Ltype;", "vAA = object static field."),
        Entry("sget-boolean vAA, Lpkg/Cls;->field:Z", "vAA = boolean static field."),
        Entry("sget-byte vAA, Lpkg/Cls;->field:B", "vAA = byte static field."),
        Entry("sget-char vAA, Lpkg/Cls;->field:C", "vAA = char static field."),
        Entry("sget-short vAA, Lpkg/Cls;->field:S", "vAA = short static field."),
        Entry("sput vAA, Lpkg/Cls;->field:I", "Static field = vAA (int/float)."),
        Entry("sput-wide vAA, Lpkg/Cls;->field:J", "Static field = vAA, vAA+1 (long/double)."),
        Entry("sput-object vAA, Lpkg/Cls;->field:Ltype;", "Static field = object vAA."),
        Entry("sput-boolean vAA, Lpkg/Cls;->field:Z", "Static field = boolean vAA."),
        Entry("sput-byte vAA, Lpkg/Cls;->field:B", "Static field = byte vAA."),
        Entry("sput-char vAA, Lpkg/Cls;->field:C", "Static field = char vAA."),
        Entry("sput-short vAA, Lpkg/Cls;->field:S", "Static field = short vAA."),
        Entry("invoke-virtual {vC, …}, Lpkg/Cls;->method(args)ret", "Calls a virtual method; vC is the object (this)."),
        Entry("invoke-super {vC, …}, Lpkg/Cls;->method(args)ret", "Calls the superclass's version of the method."),
        Entry("invoke-direct {vC, …}, Lpkg/Cls;->method(args)ret", "Calls a private method or a constructor <init>."),
        Entry("invoke-static {…}, Lpkg/Cls;->method(args)ret", "Calls a static method."),
        Entry("invoke-interface {vC, …}, Lpkg/Iface;->method(args)ret", "Calls an interface method on the object vC."),
        Entry("invoke-virtual/range {vC .. vN}, Lpkg/Cls;->method(args)ret", "invoke-virtual with a range of registers."),
        Entry("invoke-super/range {vC .. vN}, Lpkg/Cls;->method(args)ret", "invoke-super with a range of registers."),
        Entry("invoke-direct/range {vC .. vN}, Lpkg/Cls;->method(args)ret", "invoke-direct with a range of registers."),
        Entry("invoke-static/range {vC .. vN}, Lpkg/Cls;->method(args)ret", "invoke-static with a range of registers."),
        Entry("invoke-interface/range {vC .. vN}, Lpkg/Iface;->method(args)ret", "invoke-interface with a range of registers."),
        Entry("invoke-polymorphic {vC, …}, Ljava/lang/invoke/MethodHandle;->invoke([Ljava/lang/Object;)Ljava/lang/Object;, proto", "Calls a signature-polymorphic method (MethodHandle)."),
        Entry("invoke-custom {…}, call_site", "Calls through an invokedynamic call site."),
        Entry("neg-int vA, vB", "vA = -vB (int). Also neg-long, neg-float, neg-double."),
        Entry("not-int vA, vB", "vA = ~vB (int). Also not-long."),
        Entry("int-to-long vA, vB", "Converts. Also int-to-float, int-to-double, long-to-int, long-to-float, long-to-double, float-to-int, float-to-long, float-to-double, double-to-int, double-to-long, double-to-float."),
        Entry("int-to-byte vA, vB", "Narrows an int to byte. Also int-to-char, int-to-short."),
        Entry("add-int vAA, vBB, vCC", "vAA = vBB + vCC. Also -long, -float, -double."),
        Entry("sub-int vAA, vBB, vCC", "vAA = vBB - vCC. Also -long, -float, -double."),
        Entry("mul-int vAA, vBB, vCC", "vAA = vBB * vCC. Also -long, -float, -double."),
        Entry("div-int vAA, vBB, vCC", "vAA = vBB / vCC. Also -long, -float, -double."),
        Entry("rem-int vAA, vBB, vCC", "vAA = vBB % vCC. Also -long, -float, -double."),
        Entry("and-int vAA, vBB, vCC", "vAA = vBB & vCC. Also and-long."),
        Entry("or-int vAA, vBB, vCC", "vAA = vBB | vCC. Also or-long."),
        Entry("xor-int vAA, vBB, vCC", "vAA = vBB ^ vCC. Also xor-long."),
        Entry("shl-int vAA, vBB, vCC", "vAA = vBB << vCC. Also shl-long."),
        Entry("shr-int vAA, vBB, vCC", "vAA = vBB >> vCC (signed). Also shr-long."),
        Entry("ushr-int vAA, vBB, vCC", "vAA = vBB >>> vCC (unsigned). Also ushr-long."),
        Entry("add-int/2addr vA, vB", "vA = vA + vB. Every binary operation has a /2addr form."),
        Entry("add-int/lit16 vA, vB, #+CCCC", "vA = vB + literal (16-bit). Also rsub, mul, div, rem, and, or, xor."),
        Entry("add-int/lit8 vAA, vBB, #+CC", "vAA = vBB + literal (8-bit). Also rsub, mul, div, rem, and, or, xor, shl, shr, ushr."),
        Entry("rsub-int vA, vB, #+CCCC", "vA = literal - vB (reverse subtract)."),
        Entry(".class <flags> Lpkg/Cls;", "Declares the class."),
        Entry(".super Lpkg/Parent;", "The superclass."),
        Entry(".implements Lpkg/Iface;", "An interface the class implements."),
        Entry(".source \"File.java\"", "The source file name (for stack traces)."),
        Entry(".field <flags> name:type [= value]", "Declares a field, with an optional initial value for static ones."),
        Entry(".method <flags> name(args)ret", "Starts a method; .end method closes it."),
        Entry(".registers N", "Total registers of the method (locals + parameters)."),
        Entry(".locals N", "Local registers only; parameters come after them as p0, p1…"),
        Entry(".param pN, \"name\"", "Names a parameter (debug info)."),
        Entry(".line N", "Source line of the next instructions (debug info)."),
        Entry(".local vN, \"name\":type", "Names a local variable (debug info)."),
        Entry(".catch Lpkg/Exc; {:try_start .. :try_end} :handler", "Catches that exception type in the range."),
        Entry(".catchall {:try_start .. :try_end} :handler", "Catches everything in the range (finally)."),
        Entry(".annotation <visibility> Lpkg/Ann;", "Starts an annotation (build, runtime or system); .end annotation."),
        Entry(".packed-switch 0xFIRST", "Table of a packed-switch: one label per key from FIRST."),
        Entry(".sparse-switch", "Table of a sparse-switch: key -> label pairs."),
        Entry(".array-data N", "Table for fill-array-data, elements of N bytes."),
    )

    fun matches(entry: Entry, query: String): Boolean =
        query.isBlank() || entry.syntax.contains(query.trim(), ignoreCase = true) ||
            entry.description.contains(query.trim(), ignoreCase = true)

    /** Shows the sheet; [onPick] gets the tapped instruction's name (null: nothing to insert). */
    fun show(context: Context, onPick: ((String) -> Unit)?) {
        val density = context.resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val accent = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, 0xFF2196F3.toInt())
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val search = EditText(context).apply {
            hint = context.getString(R.string.om_smali_reference_search)
            isSingleLine = true
        }
        val header = TextView(context).apply {
            text = buildString {
                append(context.getString(R.string.om_smali_reference_registers)).append('\n')
                append("V void · Z boolean · B byte · S short · C char · I int · J long · F float · D double · [ array · Lpkg/Cls; object")
            }
            setPadding(0, pad / 2, 0, pad / 2)
            textSize = 13f
        }
        val list = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (360 * density).toInt())
        }
        var dialog: androidx.appcompat.app.AlertDialog? = null
        val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            var shown = ENTRIES
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                object : RecyclerView.ViewHolder(TextView(parent.context).apply {
                    setPadding(0, pad / 3, 0, pad / 3)
                    textSize = 14f
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }) {}

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val entry = shown[position]
                val text = SpannableStringBuilder(entry.syntax)
                text.setSpan(ForegroundColorSpan(accent), 0, entry.syntax.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                text.setSpan(StyleSpan(Typeface.BOLD), 0, entry.opcode.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                text.append('\n').append(entry.description)
                (holder.itemView as TextView).apply {
                    this.text = text
                    setOnClickListener {
                        if (onPick != null) {
                            onPick(entry.opcode)
                            dialog?.dismiss()
                        }
                    }
                }
            }

            override fun getItemCount() = shown.size
        }
        list.adapter = adapter
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString().orEmpty()
                adapter.shown = ENTRIES.filter { matches(it, query) }
                adapter.notifyDataSetChanged()
            }
        })
        layout.addView(search)
        layout.addView(header)
        layout.addView(list)
        dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.om_smali_reference)
            .setView(layout)
            .setNegativeButton(R.string.close, null)
            .show()
        if (me.zhanghai.android.files.BuildConfig.DEBUG) {
            android.util.Log.i("OMDex", "Smali reference shown entries=${ENTRIES.size}")
        }
    }
}
