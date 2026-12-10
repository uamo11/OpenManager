package me.zhanghai.android.files.ftpserver

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.AttrRes
import androidx.annotation.StyleRes
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nayuki.qrcodegen.QrCode
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.clipboardManager
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.copyText
import me.zhanghai.android.files.util.valueCompat

/** Shows the server's address with its user and password as a QR code to scan from another device. */
class FtpServerQrPreference : Preference {
    constructor(context: Context) : super(context)

    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)

    constructor(context: Context, attrs: AttributeSet?, @AttrRes defStyleAttr: Int) : super(
        context, attrs, defStyleAttr
    )

    constructor(
        context: Context,
        attrs: AttributeSet?,
        @AttrRes defStyleAttr: Int,
        @StyleRes defStyleRes: Int
    ) : super(context, attrs, defStyleAttr, defStyleRes)

    init {
        isPersistent = false
    }

    override fun onClick() {
        show(context)
    }

    companion object {
        fun show(context: Context) {
            val running = FtpServerService.stateLiveData.valueCompat == FtpServerService.State.RUNNING
            if (Settings.FTP_SERVER_TEMPORARY_CREDENTIALS.valueCompat && !running) {
                Toast.makeText(context, R.string.om_ftp_qr_start_first, Toast.LENGTH_SHORT).show()
                return
            }
            val url = FtpServerUrl.getUrlWithPassword()
            if (url == null) {
                Toast.makeText(
                    context, R.string.ftp_server_url_summary_no_local_inet_address, Toast.LENGTH_SHORT
                ).show()
                return
            }
            val credentials = FtpServerUrl.credentials()
            val density = context.resources.displayMetrics.density
            val image = ImageView(context).apply {
                setImageBitmap(render(url, (240 * density).toInt()))
                contentDescription = context.getString(R.string.om_ftp_qr_title)
            }
            val label = TextView(context).apply {
                gravity = Gravity.CENTER
                setTextIsSelectable(true)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                text = buildString {
                    append(FtpServerUrl.getUrl() ?: url)
                    if (credentials != null) {
                        append('\n')
                        append(
                            context.getString(
                                R.string.om_ftp_qr_credentials, credentials.first, credentials.second
                            )
                        )
                    }
                }
            }
            val pad = (20 * density).toInt()
            val layout = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(pad, pad, pad, 0)
                addView(image)
                addView(label)
            }
            if (me.zhanghai.android.files.BuildConfig.DEBUG) {
                android.util.Log.d(
                    "OMFtp", "QR shown user=${credentials?.first ?: "anonymous"} " +
                        "temporary=${FtpServerService.temporaryCredentials != null}"
                )
            }
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.om_ftp_qr_title)
                .setView(layout)
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.ftp_server_url_menu_copy_url) { _, _ ->
                    clipboardManager.copyText(url, context)
                }
                .show()
        }

        /** Black modules on white with the 4-module quiet zone scanners expect. */
        fun render(text: String, sizePx: Int): Bitmap {
            val qr = QrCode.encodeText(text, QrCode.Ecc.MEDIUM)
            val modules = qr.size + 8
            val scale = (sizePx / modules).coerceAtLeast(1)
            val side = modules * scale
            val pixels = IntArray(side * side) { Color.WHITE }
            for (y in 0 until qr.size) {
                for (x in 0 until qr.size) {
                    if (!qr.getModule(x, y)) continue
                    val px = (x + 4) * scale
                    val py = (y + 4) * scale
                    for (dy in 0 until scale) {
                        val row = (py + dy) * side + px
                        pixels.fill(Color.BLACK, row, row + scale)
                    }
                }
            }
            return Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
        }
    }
}
