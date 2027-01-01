package com.example.gifconverter.settings

import android.app.Activity
import android.widget.TextView
import com.example.gifconverter.config.AppConfig
import com.google.android.material.slider.Slider
import java.util.Locale

/** 参数所属的滤镜组；NONE 为常驻参数，GRADFUN 参数常驻配置、仅开关控制启用。 */
enum class ParamGroup { NONE, DENOISE, SHARPEN, DEBAND, COLOR_ADJUST, GRADFUN }

/**
 * 单个数值参数的唯一定义（阶段4 表驱动）：滑杆/数值文本 id、范围、步长、
 * 格式化、默认值与 AppConfig 读写全在一行表项里。设置页绑定、
 * [AppConfig.sanitized] 钳制对齐与 [AppConfig.validate] 范围校验
 * 都读同一份表（见 [SettingsParams]），不再各写一套范围字面量。
 *
 * 滤镜子参数常驻配置（开关与参数分离）：[read] 关闭时同样返回
 * 保留值参与钳制，校验由 [ParamSpec.validateWhen] 按 enabled
 * 门控；[write] 为纯字段写入不动 enabled；[userWrite] 为用户
 * 主动修改时的写入，默认同 [write]，帧率借此退出自动帧率。
 */
data class ParamSpec(
    val key: String,
    /** 数字输入对话框标题 */
    val title: String,
    /** 无障碍标签（滑杆 contentDescription），默认去掉标题的「输入」前缀 */
    val label: String = title.removePrefix("输入"),
    val sliderId: Int,
    val valueId: Int,
    val min: Float,
    val max: Float,
    val step: Float,
    /** 显示与对话框的小数位数 */
    val decimals: Int,
    val isInteger: Boolean,
    val defaultValue: Float,
    /** validate 报错文案；同组参数共用文案时只报一次 */
    val errorMessage: String,
    val group: ParamGroup = ParamGroup.NONE,
    /** 显示后缀（如播放速度的 x） */
    val suffix: String = "",
    /** 特殊显示（如循环次数 0 显示「无限」），优先于 decimals/suffix */
    val formatOverride: ((Float) -> String)? = null,
    /** validate 是否同时要求步长对齐（锐化尺寸须为奇数） */
    val validateAligned: Boolean = false,
    /** validate 生效条件（滤镜关闭时不校验其保留参数） */
    val validateWhen: (AppConfig) -> Boolean = { true },
    val read: (AppConfig) -> Float?,
    val write: (AppConfig, Float) -> AppConfig,
    val userWrite: (AppConfig, Float) -> AppConfig = write
) {
    /** 钳制并按步长对齐（以 min 为原点）；非有限值回退默认值。 */
    fun align(value: Float): Float =
        AppConfig.alignToStep(if (value.isFinite()) value else defaultValue, min, max, step)

    /** 是否在合法范围内（有限、范围内、需要时步长对齐）。 */
    fun isInRange(value: Float): Boolean =
        value.isFinite() && value in min..max &&
            (!validateAligned || align(value) == value)

    /** 数值文本显示格式；固定 Locale.US，避免逗号小数地区显示/解析不一致。 */
    fun format(value: Float): String =
        formatOverride?.invoke(value)
            ?: String.format(Locale.US, "%.${decimals}f%s", value, suffix)

    /** 数字输入对话框的初始文本（不带后缀/特殊文案，可直接解析）。 */
    fun formatForDialog(value: Float): String =
        String.format(Locale.US, "%.${decimals}f", value)

    /** 解析数字输入：接受逗号小数点，解析后钳制对齐；非法返回 null。 */
    fun parseInput(text: String): Float? = parseInputDetailed(text)?.value

    /** 数字输入解析结果：越界/步长对齐不再静默，调用方据此提示用户。 */
    data class ParsedInput(
        val value: Float,
        val outOfRange: Boolean,
        val stepAdjusted: Boolean
    )

    fun parseInputDetailed(text: String): ParsedInput? {
        val parsed = text.trim().replace(',', '.').toFloatOrNull() ?: return null
        if (!parsed.isFinite()) return null
        val aligned = align(parsed)
        val outOfRange = parsed < min || parsed > max
        return ParsedInput(
            value = aligned,
            outOfRange = outOfRange,
            stepAdjusted = !outOfRange &&
                kotlin.math.abs(aligned - parsed) > 0.0001f
        )
    }

    /** 对话框范围/步长提示（如「范围 5-30，步长 1」），与参数表单源。 */
    fun rangeHint(): String =
        "范围 ${trimNumber(min)}-${trimNumber(max)}，步长 ${trimNumber(step)}"

    /** 越界钳制提示文案（纯函数）：说明已调整到边界值，不静默。 */
    fun clampedNotice(parsed: ParsedInput): String? = when {
        parsed.outOfRange ->
            "超出${rangeHint()}，已调整为 ${format(parsed.value)}"
        parsed.stepAdjusted ->
            "已按步长 ${trimNumber(step)} 调整为 ${format(parsed.value)}"
        else -> null
    }

    private fun trimNumber(value: Float): String =
        if (value % 1f == 0f) value.toInt().toString()
        else String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
}

/**
 * 把参数表绑到设置页视图：滑杆范围/步长以表为准写入控件，
 * 用户调整（触摸拖动、TalkBack、键盘均走 onChange 的 fromUser）
 * 即时写回配置，数值文本点击走数字输入回调，refresh 按表回填。
 */
class ParamBinder(
    private val activity: Activity,
    private val specs: List<ParamSpec>,
    private val getConfig: () -> AppConfig,
    private val setConfig: (AppConfig) -> Unit,
    private val isLoading: () -> Boolean,
    /** 该参数当前显示值（滤镜关闭时为保留的子参数值） */
    private val displayValue: (ParamSpec) -> Float,
    /** 显示文本特例（如自动帧率），返回 null 走表内格式化 */
    private val displayTextOverride: (ParamSpec, Float) -> String? = { _, _ -> null },
    /** 数值文本是否可点开数字输入（滤镜关闭时不可） */
    private val canInputNumber: (ParamSpec) -> Boolean = { true },
    private val onNumberClick: (ParamSpec, Float) -> Unit,
    private val onUserChanged: (ParamSpec) -> Unit = {}
) {
    private val sliders = mutableMapOf<String, Slider>()
    private val valueViews = mutableMapOf<String, TextView>()

    fun bind() {
        for (spec in specs) {
            val slider = activity.findViewById<Slider>(spec.sliderId)
            val valueView = activity.findViewById<TextView>(spec.valueId)
            sliders[spec.key] = slider
            valueViews[spec.key] = valueView
            // 范围/步长单源：以参数表为准覆盖布局里的同值属性
            slider.valueFrom = spec.min
            slider.valueTo = spec.max
            slider.stepSize = spec.step
            slider.contentDescription = spec.label
            valueView.contentDescription = "${spec.label}数值，点击输入"
            valueView.isClickable = true
            valueView.isFocusable = true
            slider.addOnChangeListener { _, value, fromUser ->
                if (fromUser && !isLoading()) {
                    setConfig(spec.userWrite(getConfig(), value))
                    onUserChanged(spec)
                }
                valueView.text = displayTextOverride(spec, value) ?: spec.format(value)
            }
            valueView.setOnClickListener {
                if (canInputNumber(spec)) onNumberClick(spec, slider.value)
            }
        }
    }

    /** 按当前配置（或缓存显示值）回填单个参数的滑杆与数值文本。 */
    fun refresh(spec: ParamSpec) {
        val slider = sliders[spec.key] ?: return
        slider.value = spec.align(displayValue(spec))
        // 赋值未变化时 onChange 不触发，文本仍须按当前口径刷新（如自动帧率文案）
        valueViews[spec.key]?.text =
            displayTextOverride(spec, slider.value) ?: spec.format(slider.value)
    }

    fun refreshAll() = specs.forEach(::refresh)

    fun refreshGroup(group: ParamGroup) =
        specs.filter { it.group == group }.forEach(::refresh)

    fun setGroupEnabled(group: ParamGroup, enabled: Boolean) {
        specs.filter { it.group == group }
            .forEach { sliders[it.key]?.isEnabled = enabled }
    }

    fun setEnabled(key: String, enabled: Boolean) {
        sliders[key]?.isEnabled = enabled
    }

    fun slider(key: String): Slider? = sliders[key]

    fun valueView(key: String): TextView? = valueViews[key]

    /** 全部滑杆当前位置（保存/旋转前同步进配置用）。 */
    fun values(): Map<String, Float> =
        sliders.mapValues { (_, slider) -> slider.value }
}
