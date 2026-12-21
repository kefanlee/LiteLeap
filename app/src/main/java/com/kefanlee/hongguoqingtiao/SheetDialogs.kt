package com.kefanlee.hongguoqingtiao

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.isVisible
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * 统一的 Material 3 底部圆角抽屉弹窗：
 * 替代传统居中 AlertDialog，视野更轻盈，支持下滑关闭与自适应高度。
 */
internal object SheetDialogs {

    data class Action(val label: String, val dismiss: Boolean = true, val onClick: () -> Unit = {})

    fun show(
        context: Context,
        title: String,
        message: CharSequence,
        subtitle: String? = null,
        monospace: Boolean = false,
        selectable: Boolean = false,
        cancelable: Boolean = true,
        primary: Action? = null,
        secondary: Action? = null,
        tertiary: Action? = null,
        onDismiss: (() -> Unit)? = null
    ): BottomSheetDialog {
        val dialog = BottomSheetDialog(context)
        val root = LayoutInflater.from(context).inflate(R.layout.sheet_message, null)
        root.findViewById<View>(R.id.sheetHandle).isVisible = cancelable
        root.findViewById<TextView>(R.id.sheetTitle).text = title
        val sub = root.findViewById<TextView>(R.id.sheetSubtitle)
        sub.isVisible = !subtitle.isNullOrBlank()
        if (!subtitle.isNullOrBlank()) sub.text = subtitle

        val msg = root.findViewById<TextView>(R.id.sheetMessage)
        msg.text = message
        if (monospace) {
            msg.typeface = Typeface.MONOSPACE
            msg.textSize = 12f
        }
        if (selectable) msg.setTextIsSelectable(true)

        val scroll = root.findViewById<ScrollView>(R.id.sheetScroll)
        val dm = context.resources.displayMetrics
        val maxScrollHeight = (dm.heightPixels * 0.36f).toInt()
        val widthSpec = View.MeasureSpec.makeMeasureSpec(
            minOf(dm.widthPixels, (520 * dm.density).toInt()) - (68 * dm.density).toInt(),
            View.MeasureSpec.AT_MOST
        )
        msg.measure(widthSpec, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        if (msg.measuredHeight > maxScrollHeight) {
            scroll.layoutParams = scroll.layoutParams.apply { height = maxScrollHeight }
        }

        fun bind(id: Int, action: Action?) {
            val btn = root.findViewById<Button>(id)
            btn.isVisible = action != null
            if (action != null) {
                btn.text = action.label
                btn.setOnClickListener {
                    if (action.dismiss) dialog.dismiss()
                    action.onClick()
                }
            }
        }

        bind(R.id.sheetPrimary, primary)
        bind(R.id.sheetSecondary, secondary)
        bind(R.id.sheetTertiary, tertiary)
        root.findViewById<View>(R.id.sheetSecondaryRow).isVisible = secondary != null || tertiary != null

        dialog.setContentView(root)
        dialog.setCancelable(cancelable)
        dialog.setCanceledOnTouchOutside(cancelable)
        dialog.behavior.apply {
            maxWidth = (520 * dm.density).toInt()
            maxHeight = (dm.heightPixels * 0.62f).toInt()
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
            isDraggable = cancelable
        }
        dialog.setOnShowListener {
            val sheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            sheet?.setBackgroundColor(Color.TRANSPARENT)
        }
        if (onDismiss != null) {
            dialog.setOnDismissListener { onDismiss() }
        }
        dialog.show()
        return dialog
    }

    /** 统一风格的自定义内容底部悬浮抽屉（24dp 四角圆角 + 平板最大宽度限制）。 */
    fun showCustom(
        context: Context,
        layoutRes: Int,
        onDismiss: (() -> Unit)? = null,
        bind: (dialog: BottomSheetDialog, root: View) -> Unit
    ): BottomSheetDialog {
        val dialog = BottomSheetDialog(context)
        val root = LayoutInflater.from(context).inflate(layoutRes, null)
        bind(dialog, root)
        dialog.setContentView(root)
        val dm = context.resources.displayMetrics
        dialog.behavior.apply {
            maxWidth = (520 * dm.density).toInt()
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
        }
        dialog.setOnShowListener {
            val sheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            sheet?.setBackgroundColor(Color.TRANSPARENT)
        }
        if (onDismiss != null) dialog.setOnDismissListener { onDismiss() }
        dialog.show()
        return dialog
    }
}
