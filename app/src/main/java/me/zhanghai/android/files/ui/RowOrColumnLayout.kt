package me.zhanghai.android.files.ui

import android.content.Context
import android.util.AttributeSet
import android.widget.LinearLayout

/** Its views in a row, or one below the other where the row does not fit (half a screen). */
class RowOrColumnLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            orientation = HORIZONTAL
            super.onMeasure(
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), heightMeasureSpec
            )
            if (measuredWidth > MeasureSpec.getSize(widthMeasureSpec)) orientation = VERTICAL
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
