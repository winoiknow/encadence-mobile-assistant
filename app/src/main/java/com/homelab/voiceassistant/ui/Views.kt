package com.homelab.voiceassistant.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.widget.Button

internal fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

/** Rounded, 48 dp tall text button shared by the turn surfaces. */
internal fun pillButton(context: Context, label: String, bg: Int, fg: Int, onClick: () -> Unit): Button =
    Button(context).apply {
        text = label
        isAllCaps = false
        setTextColor(fg); textSize = 16f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        stateListAnimator = null
        minHeight = context.dp(48); minimumHeight = context.dp(48)
        setPadding(context.dp(20), 0, context.dp(20), 0)
        val shape = GradientDrawable().apply { cornerRadius = context.dp(24).toFloat(); setColor(bg) }
        background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), shape, null)
        setOnClickListener { onClick() }
    }
