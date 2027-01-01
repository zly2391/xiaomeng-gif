package com.example.gifconverter.editor

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import com.example.gifconverter.R
import com.google.android.material.button.MaterialButton
import kotlin.math.roundToInt

/**
 * 剪辑文字编辑对话框（程序化构建，无新布局文件）：
 * 文本输入（多行）、预设色板 + HSV 滑杆自定义颜色 + 十六进制、
 * 字号/不透明度滑杆、描边开关与描边色、粗体、九宫格位置。
 * 所有改动经 [onLiveChange] 实时反映到编辑页预览；
 * 点「确定」保留，点「取消」由调用方恢复打开前配置。
 */
object TextEditDialog {

    fun show(
        context: Context,
        initial: TextOverlayConfig,
        onLiveChange: (TextOverlayConfig) -> Unit,
        onConfirm: (TextOverlayConfig) -> Unit,
        onCancel: () -> Unit
    ) {
        var cfg = initial.sanitized()
        // 当前颜色编辑目标：true=文字颜色，false=描边颜色
        var editingTextColor = true
        var updatingUi = false
        val density = context.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).roundToInt()

        // LakeUI 胶囊描边按钮（替代老灰 Button）：毛玻璃面 + 细边框 + 品牌字
        fun pillButton(text: String): MaterialButton = MaterialButton(context).apply {
            this.text = text
            isAllCaps = false
            cornerRadius = dp(999)
            backgroundTintList = android.content.res.ColorStateList.valueOf(
                context.getColor(R.color.color_glass)
            )
            setTextColor(context.getColor(R.color.color_accent_text))
            strokeColor = android.content.res.ColorStateList.valueOf(
                context.getColor(R.color.color_glass_stroke)
            )
            strokeWidth = dp(1)
            minHeight = dp(48)
            insetTop = dp(4)
            insetBottom = dp(4)
        }

        fun brandSeekBar(): SeekBar = SeekBar(context).apply {
            val brand = android.content.res.ColorStateList.valueOf(
                context.getColor(R.color.color_accent)
            )
            progressTintList = brand
            thumbTintList = brand
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(
                context.getColor(R.color.color_divider)
            )
        }

        // 色板圆圈背景：未选中统一中性灰描边（白圈在白底、黑圈在深底都可见）；
        // 选中加粗描边按色块明度取黑/白——旧版选中一律白描边，
        // 选中白色时白填充+白描边在白底对话框上整圈消失
        fun swatchBackground(color: Int, selected: Boolean): GradientDrawable {
            val luminance = 0.299 * Color.red(color) +
                0.587 * Color.green(color) + 0.114 * Color.blue(color)
            return GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
                setStroke(
                    if (selected) dp(3) else dp(1),
                    when {
                        !selected -> 0xFF9E9E9E.toInt()
                        luminance > 160 -> Color.BLACK
                        else -> Color.WHITE
                    }
                )
            }
        }

        fun emit() {
            if (!updatingUi) onLiveChange(cfg)
        }

        // 颜色 UI 刷新：色板点击在定义处之前引用，先声明持有者、后赋值
        var refreshColorUi: () -> Unit = {}

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            // 底部留足 padding：滚动到底时九宫格最后一行完整露出，
            // 不被对话框按钮区贴边遮住
            setPadding(dp(20), dp(12), dp(20), dp(28))
        }

        fun label(text: String): TextView = TextView(context).apply {
            this.text = text
            textSize = 13f
            setPadding(0, dp(12), 0, dp(4))
        }

        // ---- 文本输入（多行） ----
        val editText = EditText(context).apply {
            // 文本长度上限与 sanitized 同口径：输入阶段就钳制，
            // 不让超长文本进预览渲染与 savedState Bundle
            filters = arrayOf(
                InputFilter.LengthFilter(TextOverlayConfig.MAX_TEXT_LENGTH)
            )
            hint = "输入要叠加的文字（可多行，清空则无文字）"
            setText(cfg.text)
            setSelection(cfg.text.length)
            minLines = 1
            maxLines = 4
            gravity = Gravity.TOP or Gravity.START
            background = context.getDrawable(R.drawable.bg_input_glass)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        root.addView(editText)
        editText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                cfg = cfg.copy(
                    text = (s?.toString() ?: "")
                        .take(TextOverlayConfig.MAX_TEXT_LENGTH)
                )
                emit()
            }
        })

        // ---- 颜色目标切换 ----
        root.addView(label("颜色（点色板或拖滑杆自定义）"))
        val targetRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val btnTextColor = pillButton("文字颜色")
        val btnStrokeColor = pillButton("描边颜色")
        targetRow.addView(
            btnTextColor,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        targetRow.addView(
            btnStrokeColor,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        root.addView(targetRow)

        val hexLabel = TextView(context).apply { textSize = 13f }
        root.addView(hexLabel)

        // ---- 预设色板（每行 8 色，选中色加粗描边，颜色按明度取黑/白） ----
        val paletteViews = mutableListOf<Pair<Int, View>>()
        val paletteContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        TextOverlayConfig.PALETTE.chunked(8).forEach { rowColors ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            rowColors.forEach { color ->
                val swatch = View(context).apply {
                    // 初始小尺寸防首帧溢出，布局后按容器实际宽精确适配（见下）
                    layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply {
                        setMargins(dp(4), dp(4), dp(4), dp(4))
                    }
                    setOnClickListener {
                        cfg = if (editingTextColor) {
                            cfg.copy(colorArgb = color)
                        } else {
                            cfg.copy(strokeColorArgb = color, strokeEnabled = true)
                        }
                        refreshColorUi()
                        emit()
                    }
                }
                paletteViews.add(color to swatch)
                row.addView(swatch)
            }
            paletteContainer.addView(row)
        }
        root.addView(paletteContainer)
        // 色板适配对话框宽度：8 个圆圈+间距恰好填满容器，
        // 任何屏幕宽/字体缩放下首尾色与选中圈都完整可见不裁切
        paletteContainer.post {
            val available = paletteContainer.width
            if (available > 0) {
                val size = (available / 8 - dp(8)).coerceIn(dp(24), dp(40))
                paletteViews.forEach { (_, view) ->
                    view.layoutParams = LinearLayout.LayoutParams(size, size).apply {
                        setMargins(dp(4), dp(4), dp(4), dp(4))
                    }
                }
            }
        }

        // ---- HSV 自定义颜色 ----
        val hsvLabels = listOf("色相", "饱和度", "明度")
        val hsvBars = hsvLabels.map { name ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(TextView(context).apply {
                text = name
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams(dp(52), ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            val bar = brandSeekBar().apply {
                max = 360
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
            }
            row.addView(bar)
            root.addView(row)
            bar
        }
        hsvBars[1].max = 100
        hsvBars[2].max = 100

        val hexRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val hexEdit = EditText(context).apply {
            hint = "#RRGGBB"
            setSingleLine(true)
            background = context.getDrawable(R.drawable.bg_input_glass)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        val btnHexApply = pillButton("应用")
        hexRow.addView(hexEdit)
        hexRow.addView(btnHexApply)
        root.addView(hexRow)
        btnHexApply.setOnClickListener {
            val parsed = TextOverlayConfig.parseHex(hexEdit.text.toString())
            if (parsed != null) {
                cfg = if (editingTextColor) {
                    cfg.copy(colorArgb = parsed)
                } else {
                    cfg.copy(strokeColorArgb = parsed, strokeEnabled = true)
                }
                refreshColorUi()
                emit()
            } else {
                hexEdit.error = "格式应为 #RRGGBB"
            }
        }

        fun currentTargetColor(): Int =
            if (editingTextColor) cfg.colorArgb else cfg.strokeColorArgb

        refreshColorUi = {
            updatingUi = true
            btnTextColor.alpha = if (editingTextColor) 1f else 0.55f
            btnStrokeColor.alpha = if (editingTextColor) 0.55f else 1f
            val target = currentTargetColor()
            hexLabel.text = (if (editingTextColor) "文字颜色 " else "描边颜色 ") +
                TextOverlayConfig.hexOf(target)
            paletteViews.forEach { (color, view) ->
                val selected = color == target
                view.background = swatchBackground(color, selected)
                view.contentDescription = TextOverlayConfig.hexOf(color)
            }
            val hsv = TextOverlayConfig.argbToHsv(target)
            hsvBars[0].progress = hsv[0].roundToInt().coerceIn(0, 360)
            hsvBars[1].progress = (hsv[1] * 100).roundToInt().coerceIn(0, 100)
            hsvBars[2].progress = (hsv[2] * 100).roundToInt().coerceIn(0, 100)
            updatingUi = false
        }

        btnTextColor.setOnClickListener {
            editingTextColor = true
            refreshColorUi()
        }
        btnStrokeColor.setOnClickListener {
            editingTextColor = false
            refreshColorUi()
        }
        hsvBars.forEach { bar ->
            bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser || updatingUi) return
                    val color = TextOverlayConfig.hsvToArgb(
                        hsvBars[0].progress.toFloat(),
                        hsvBars[1].progress / 100f,
                        hsvBars[2].progress / 100f
                    )
                    cfg = if (editingTextColor) {
                        cfg.copy(colorArgb = color)
                    } else {
                        cfg.copy(strokeColorArgb = color, strokeEnabled = true)
                    }
                    // 只刷新色板选中态与十六进制显示，不回写滑杆避免抖动
                    val target = currentTargetColor()
                    hexLabel.text = (if (editingTextColor) "文字颜色 " else "描边颜色 ") +
                        TextOverlayConfig.hexOf(target)
                    paletteViews.forEach { (c, view) ->
                        val selected = c == target
                        view.background = swatchBackground(c, selected)
                    }
                    emit()
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }

        // ---- 字号 / 不透明度 ----
        val sizeLabel = label("")
        root.addView(sizeLabel)
        val sizeBar = brandSeekBar().apply {
            // 2.5%..20%，步进 0.5%
            max = ((TextOverlayConfig.MAX_SIZE_PERCENT -
                TextOverlayConfig.MIN_SIZE_PERCENT) * 2).roundToInt()
            progress = ((cfg.sizePercent - TextOverlayConfig.MIN_SIZE_PERCENT) * 2)
                .roundToInt().coerceIn(0, max)
        }
        root.addView(sizeBar)
        fun refreshSizeLabel() {
            sizeLabel.text = "字号（占画面宽 ${"%.1f".format(cfg.sizePercent)}%）"
        }
        refreshSizeLabel()
        sizeBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                cfg = cfg.copy(
                    sizePercent = TextOverlayConfig.MIN_SIZE_PERCENT + progress / 2f
                )
                refreshSizeLabel()
                emit()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        val opacityLabel = label("")
        root.addView(opacityLabel)
        val opacityBar = brandSeekBar().apply {
            max = 90
            progress = ((cfg.opacity - TextOverlayConfig.MIN_OPACITY) * 100)
                .roundToInt().coerceIn(0, 90)
        }
        root.addView(opacityBar)
        fun refreshOpacityLabel() {
            opacityLabel.text = "不透明度 ${(cfg.opacity * 100).roundToInt()}%"
        }
        refreshOpacityLabel()
        opacityBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                cfg = cfg.copy(opacity = TextOverlayConfig.MIN_OPACITY + progress / 100f)
                refreshOpacityLabel()
                emit()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // ---- 描边 / 粗体开关 ----
        val switchRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        val switchTint = android.content.res.ColorStateList(
            arrayOf(
                intArrayOf(android.R.attr.state_checked),
                intArrayOf()
            ),
            intArrayOf(
                context.getColor(R.color.color_accent),
                context.getColor(R.color.color_divider)
            )
        )
        val strokeSwitch = SwitchCompat(context).apply {
            thumbTintList = switchTint
            trackTintList = switchTint
            text = "描边"
            isChecked = cfg.strokeEnabled
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        val boldSwitch = SwitchCompat(context).apply {
            thumbTintList = switchTint
            trackTintList = switchTint
            text = "粗体"
            isChecked = cfg.bold
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        switchRow.addView(strokeSwitch)
        switchRow.addView(boldSwitch)
        root.addView(switchRow)
        strokeSwitch.setOnCheckedChangeListener { _, checked ->
            cfg = cfg.copy(strokeEnabled = checked)
            emit()
        }
        boldSwitch.setOnCheckedChangeListener { _, checked ->
            cfg = cfg.copy(bold = checked)
            emit()
        }

        // ---- 九宫格位置 ----
        root.addView(label("位置（也可拖动文字、双指缩放大小）"))
        val gridNames = listOf(
            "左上", "上中", "右上",
            "左中", "居中", "右中",
            "左下", "下中", "右下"
        )
        TextOverlayConfig.NINE_GRID.chunked(3).forEachIndexed { rowIndex, rowPositions ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            rowPositions.forEachIndexed { colIndex, (x, y) ->
                val btn = pillButton(gridNames[rowIndex * 3 + colIndex]).apply {
                    setOnClickListener {
                        cfg = cfg.copy(posX = x, posY = y)
                        emit()
                    }
                }
                row.addView(
                    btn,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                )
            }
            root.addView(row)
        }

        refreshColorUi()

        val scroll = ScrollView(context).apply {
            addView(root)
            // 滚动条常显，提示内容可滚动到底（九宫格在最下方）
            isScrollbarFadingEnabled = false
        }
        AlertDialog.Builder(context)
            .setTitle("文字")
            .setView(scroll)
            .setPositiveButton("确定") { _, _ -> onConfirm(cfg.sanitized()) }
            .setNeutralButton("清除文字") { _, _ ->
                val cleared = cfg.copy(text = "")
                onLiveChange(cleared)
                onConfirm(cleared)
            }
            .setNegativeButton("取消") { _, _ -> onCancel() }
            .setOnCancelListener { onCancel() }
            .show()
    }
}
