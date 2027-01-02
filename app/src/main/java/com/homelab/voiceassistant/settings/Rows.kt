package com.homelab.voiceassistant.settings

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.content.withStyledAttributes
import androidx.core.view.isVisible
import com.homelab.voiceassistant.R

/** A title with a line of explanation or status, and a button (rowButton) or otherwise a switch. */
class SettingRow(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    val button: Button
    private val toggle: SwitchCompat
    private val detail: TextView
    /** The switch only shows what is already set, so it must not act. */
    private var showing = false

    init {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = (56 * resources.displayMetrics.density).toInt()
        inflate(context, R.layout.row, this)
        button = findViewById(R.id.rowButton)
        toggle = findViewById(R.id.rowSwitch)
        detail = findViewById(R.id.rowDetail)
        // Rows share these ids, so Android would give every switch the state of the last one.
        toggle.isSaveEnabled = false
        context.withStyledAttributes(attrs, R.styleable.SettingRow) {
            val title = getString(R.styleable.SettingRow_rowTitle)
            val action = getString(R.styleable.SettingRow_rowButton)
            findViewById<TextView>(R.id.rowTitle).text = title
            show(getString(R.styleable.SettingRow_rowDetail))
            button.isVisible = action != null
            toggle.isVisible = action == null
            button.text = action
            button.contentDescription = "$action, $title"
            toggle.contentDescription = title
            if (action == null) setOnClickListener { if (toggle.isEnabled) toggle.toggle() }
        }
    }

    fun show(text: CharSequence?, color: Int = R.color.status_optional) {
        detail.isVisible = !text.isNullOrEmpty()
        detail.text = text
        detail.setTextColor(ContextCompat.getColor(context, color))
    }

    /** Green when it's allowed, otherwise amber, or gray with what it's for if it's [optional]. */
    fun showGranted(ok: Boolean, optional: Int? = null) {
        show(
            context.getString(if (ok) R.string.status_granted else optional ?: R.string.status_missing),
            if (ok) R.color.status_done else if (optional == null) R.color.status_to_do else R.color.status_optional,
        )
        button.isEnabled = !ok
    }

    var isOn: Boolean
        get() = toggle.isChecked
        set(on) { showing = true; toggle.isChecked = on; showing = false }

    fun onSwitch(act: (Boolean) -> Unit) = toggle.setOnCheckedChangeListener { _, on -> if (!showing) act(on) }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        toggle.isEnabled = enabled
    }
}

/** A value that is set by sliding, with its name and number above it. */
class SliderRow(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    private val slider: SeekBar
    private val label: TextView

    init {
        orientation = VERTICAL
        inflate(context, R.layout.slider, this)
        slider = findViewById(R.id.sliderBar)
        label = findViewById(R.id.sliderLabel)
        slider.isSaveEnabled = false
        context.withStyledAttributes(attrs, R.styleable.SliderRow) {
            slider.max = getInt(R.styleable.SliderRow_sliderMax, 100)
            findViewById<TextView>(R.id.sliderHint).apply {
                text = getString(R.styleable.SliderRow_sliderHint)
                isVisible = text.isNotEmpty()
            }
        }
    }

    /** [save] gets every change, also those made without touching, such as by TalkBack. */
    fun bind(value: Int, describe: (Int) -> String, save: (Int) -> Unit) {
        slider.progress = value.coerceIn(0, slider.max)
        fun show() { label.text = describe(slider.progress); slider.contentDescription = label.text }
        show()
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) { show(); if (fromUser) save(value) }
            override fun onStartTrackingTouch(bar: SeekBar?) {}
            override fun onStopTrackingTouch(bar: SeekBar?) {}
        })
    }
}
