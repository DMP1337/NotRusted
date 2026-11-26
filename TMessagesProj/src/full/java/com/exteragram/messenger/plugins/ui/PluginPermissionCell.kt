package com.exteragram.messenger.plugins.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.LocaleController
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.CheckBox2
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.Switch

@SuppressLint("ViewConstructor")
class PluginPermissionCell @JvmOverloads constructor(
    context: Context,
    type: Int,
    private val resourcesProvider: Theme.ResourcesProvider? = null,
) : FrameLayout(context) {

    private val root: LinearLayout
    private val titleView: TextView
    private val subtitleView: TextView
    private val evidenceView: TextView
    private val expandView: ImageView
    private val checkBox: CheckBox2?
    private val switchView: Switch?

    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var needDivider = false

    private var permission: String? = null
    private var expanded = false
    private var hasEvidence = false
    private var onExpandChanged: Runnable? = null

    init {
        root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        addView(root, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat()))

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        root.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

        if (type == TYPE_CHECKBOX) {
            checkBox = CheckBox2(context, 21, resourcesProvider).apply {
                setColor(Theme.key_checkbox, Theme.key_checkboxDisabled, Theme.key_checkboxCheck)
                setDrawUnchecked(true)
                setDrawBackgroundAsArc(10)
            }
            switchView = null
            row.addView(
                checkBox,
                LayoutHelper.createLinear(21, 21, Gravity.CENTER_VERTICAL, 21, 0, 13, 0),
            )
        } else {
            checkBox = null
            switchView = Switch(context, resourcesProvider).apply {
                setColors(
                    Theme.key_switchTrack,
                    Theme.key_switchTrackChecked,
                    Theme.key_windowBackgroundWhite,
                    Theme.key_windowBackgroundWhite,
                )
            }
        }

        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        row.addView(
            texts,
            LayoutHelper.createLinear(
                0,
                LayoutHelper.WRAP_CONTENT,
                1f,
                Gravity.CENTER_VERTICAL,
                if (type == TYPE_CHECKBOX) 0 else 21,
                10,
                0,
                10,
            ),
        )

        titleView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16f)
            setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourcesProvider))
        }
        texts.addView(titleView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

        subtitleView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
            setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2, resourcesProvider))
            visibility = GONE
        }
        texts.addView(
            subtitleView,
            LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 2f, 0f, 0f),
        )

        expandView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER
            setImageResource(R.drawable.arrow_more)
            colorFilter = PorterDuffColorFilter(
                Theme.getColor(Theme.key_windowBackgroundWhiteGrayIcon, resourcesProvider),
                PorterDuff.Mode.MULTIPLY,
            )
            background = Theme.createSelectorDrawable(
                Theme.getColor(Theme.key_listSelector, resourcesProvider),
                1,
                AndroidUtilities.dp(18f),
            )
            setOnClickListener { setExpanded(!expanded, true) }
        }
        row.addView(
            expandView,
            LayoutHelper.createLinear(
                36,
                36,
                Gravity.CENTER_VERTICAL,
                4,
                0,
                if (type == TYPE_SWITCH) 6 else 12,
                0,
            ),
        )

        if (switchView != null) {
            row.addView(
                switchView,
                LayoutHelper.createLinear(37, 40, Gravity.CENTER_VERTICAL, 0, 0, 21, 0),
            )
        }

        evidenceView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
            setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2, resourcesProvider))
            background = Theme.createRoundRectDrawable(
                AndroidUtilities.dp(10f),
                Theme.multAlpha(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2, resourcesProvider), 0.10f),
            )
            setPadding(
                AndroidUtilities.dp(12f),
                AndroidUtilities.dp(9f),
                AndroidUtilities.dp(12f),
                AndroidUtilities.dp(9f),
            )
            visibility = GONE
        }
        root.addView(
            evidenceView,
            LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 21f, 0f, 21f, 12f),
        )

        setWillNotDraw(false)
    }

    fun applyColors(title: Int, subtitle: Int, icon: Int, evidenceBackground: Int) {
        titleView.setTextColor(title)
        subtitleView.setTextColor(subtitle)
        evidenceView.setTextColor(subtitle)
        evidenceView.background = Theme.createRoundRectDrawable(AndroidUtilities.dp(12f), evidenceBackground)
        expandView.colorFilter = PorterDuffColorFilter(icon, PorterDuff.Mode.SRC_IN)
    }

    fun setOnExpandChanged(listener: Runnable?) {
        onExpandChanged = listener
    }

    fun setOnToggle(listener: Runnable?) {
        if (listener == null) {
            setOnClickListener(null)
            isClickable = false
            foreground = null
        } else {
            setOnClickListener { listener.run() }
            foreground = Theme.createSelectorDrawable(
                Theme.getColor(Theme.key_listSelector, resourcesProvider),
                2,
            )
        }
    }

    fun getPermission(): String? = permission

    fun isChecked(): Boolean {
        if (checkBox != null) {
            return checkBox.isChecked
        }
        return switchView != null && switchView.isChecked
    }

    fun setChecked(checked: Boolean, animated: Boolean) {
        if (checkBox != null) {
            checkBox.setChecked(checked, animated)
        } else {
            switchView?.setChecked(checked, animated)
        }
    }

    fun setEnabledState(enabled: Boolean) {
        isEnabled = enabled
        val alpha = if (enabled) 1f else 0.5f
        titleView.alpha = alpha
        subtitleView.alpha = alpha
        checkBox?.alpha = alpha
        switchView?.alpha = alpha
    }

    fun set(
        permission: String?,
        title: CharSequence?,
        subtitle: CharSequence?,
        evidence: List<String>?,
        divider: Boolean,
    ) {
        this.permission = permission
        needDivider = divider
        titleView.text = title
        if (TextUtils.isEmpty(subtitle)) {
            subtitleView.visibility = GONE
        } else {
            subtitleView.visibility = VISIBLE
            subtitleView.text = subtitle
        }
        hasEvidence = !evidence.isNullOrEmpty()
        expandView.visibility = if (hasEvidence) VISIBLE else GONE
        if (hasEvidence) {
            evidenceView.text = LocaleController.formatString(
                R.string.PluginsPermissionFound,
                TextUtils.join(", ", evidence!!),
            )
        }
        setExpanded(false, false)
    }

    fun setExpanded(value: Boolean, animated: Boolean) {
        expanded = value && hasEvidence
        evidenceView.visibility = if (expanded) VISIBLE else GONE
        if (animated) {
            expandView.animate().rotation(if (expanded) 180f else 0f).setDuration(180).start()
        } else {
            expandView.rotation = if (expanded) 180f else 0f
        }
        if (animated) {
            onExpandChanged?.run()
        }
        requestLayout()
    }

    fun isExpanded(): Boolean = expanded

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!needDivider) {
            return
        }
        dividerPaint.color = Theme.getColor(Theme.key_divider, resourcesProvider)
        val inset = AndroidUtilities.dp(21f)
        canvas.drawRect(
            (if (LocaleController.isRTL) 0 else inset).toFloat(),
            (measuredHeight - 1).toFloat(),
            (if (LocaleController.isRTL) measuredWidth - inset else measuredWidth).toFloat(),
            measuredHeight.toFloat(),
            dividerPaint,
        )
    }

    companion object {
        const val TYPE_CHECKBOX = 0
        const val TYPE_SWITCH = 1
    }
}
