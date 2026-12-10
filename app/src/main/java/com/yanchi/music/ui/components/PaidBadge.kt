package com.yanchi.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yanchi.music.ui.theme.Palette

/**
 * 付费 / 会员角标。
 *
 * 只有源里真给了收费标记才画：蜻蜓 `free=false`、懒人 `payType>0 || feeType>0 || listenPrice>0`。
 * 拿不到标记的源（B 站、抖音目前都没有这个字段）不画，免得凭空给人贴个"VIP"。
 */
@Composable
fun PaidBadge(
    modifier: Modifier = Modifier,
    text: String = "VIP",
) {
    Text(
        text = text,
        fontSize = 9.sp,
        fontWeight = FontWeight.SemiBold,
        color = Color.White,
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Palette.AmberDeep)
            .padding(horizontal = 4.dp, vertical = 1.dp),
    )
}
