package com.ultrap2p.app

import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Ink = androidx.compose.ui.graphics.Color(0xFF17263F)
private val Muted = androidx.compose.ui.graphics.Color(0xFF738198)
private val Cyan = androidx.compose.ui.graphics.Color(0xFF86DDF2)
private val Violet = androidx.compose.ui.graphics.Color(0xFFB9A8FF)
private val Glass = androidx.compose.ui.graphics.Color(0xAFFFFFFF)

@Composable
internal fun MenuEntry(
    title: String,
    icon: ImageVector,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color(0xFF4C83BC),
            modifier = Modifier.size(21.dp)
        )
        Spacer(Modifier.width(12.dp))
        Text(title, color = Ink, fontSize = 14.sp)
    }
}

@Composable
internal fun GlassIconButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit
) {
    Box(
        Modifier
            .size(44.dp)
            .shadow(10.dp, CircleShape)
            .background(Glass, CircleShape)
            .border(1.dp, Color(0xEFFFFFFF), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = Ink,
            modifier = Modifier.size(22.dp)
        )
    }
}

@Composable
internal fun TransferCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(27.dp)
    val outline = Brush.linearGradient(
        listOf(Cyan, Color.White, Violet, Color(0x99FFFFFF))
    )

    Row(
        Modifier
            .fillMaxWidth()
            .shadow(
                elevation = 15.dp,
                shape = shape,
                ambientColor = Color(0x5585D7EE),
                spotColor = Color(0x338B9CC4)
            )
            .background(
                Brush.linearGradient(
                    listOf(
                        Color(0xBFFFFFFF),
                        Color(0x80FFFFFF),
                        Color(0x66C8E9FF)
                    )
                ),
                shape
            )
            .border(1.5.dp, outline, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 17.dp, vertical = 22.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(68.dp)
                .shadow(
                    12.dp,
                    CircleShape,
                    ambientColor = Cyan,
                    spotColor = Violet
                )
                .background(
                    Brush.linearGradient(
                        listOf(
                            Color(0xEFFFFFFF),
                            Color(0x99BCEBFA),
                            Color(0x99E0DAFF)
                        )
                    ),
                    CircleShape
                )
                .border(1.dp, outline, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Ink,
                modifier = Modifier.size(30.dp)
            )
        }

        Spacer(Modifier.width(16.dp))

        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = Ink
            )
            Spacer(Modifier.height(5.dp))
            Text(
                text = subtitle,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = Muted
            )
        }

        Spacer(Modifier.width(7.dp))

        Icon(
            imageVector = AppIcons.ArrowForwardIos,
            contentDescription = null,
            tint = Muted,
            modifier = Modifier.size(16.dp)
        )
    }
}

@Suppress("DEPRECATION")
internal fun showServerToast(context: android.content.Context, message: String, lightColor: Int) {
    val density = context.resources.displayMetrics.density
    fun dp(value: Int) = (value * density + 0.5f).toInt()

    val container = android.widget.LinearLayout(context).apply {
        orientation = android.widget.LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        setPadding(dp(18), dp(12), dp(20), dp(12))
        background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = dp(32).toFloat()
            setColor(android.graphics.Color.rgb(250, 250, 250))
            setStroke(dp(1), android.graphics.Color.rgb(225, 229, 235))
        }
        elevation = dp(6).toFloat()
    }

    val light = android.view.View(context).apply {
        background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(lightColor)
        }
    }
    container.addView(light, android.widget.LinearLayout.LayoutParams(dp(12), dp(12)))

    val label = android.widget.TextView(context).apply {
        text = message
        textSize = 14f
        setTextColor(android.graphics.Color.rgb(35, 42, 54))
        setPadding(dp(10), 0, 0, 0)
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }
    container.addView(label, android.widget.LinearLayout.LayoutParams(
        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
    ))

    android.widget.Toast(context.applicationContext).apply {
        duration = android.widget.Toast.LENGTH_SHORT
        view = container
        setGravity(android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL, 0, dp(72))
    }.show()
}

