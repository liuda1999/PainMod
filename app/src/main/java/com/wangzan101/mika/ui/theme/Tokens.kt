package com.wangzan101.mika.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 词标「PainMod」统一用这个字重:比标题轻一档,顶栏、侧栏、回答头看起来是同一个名字。 */
val WordmarkWeight = FontWeight.Medium

/** 字号与字重。只定大小、字重、行高,颜色由用的地方给。层级从上到下递减;大字收紧、小字收敛,数字用等宽位。 */
object MikaType {
    /** 大标题:空状态、欢迎页。 */
    val LargeTitle = TextStyle(fontSize = 30.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold)
    /** 页面标题:顶栏。字距略开,科技感的力量来自这半分。 */
    val Title = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.2.sp)
    /** 正文、行标题。 */
    val Body = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal)
    /** 卡片标题等需要强调的正文。 */
    val BodyStrong = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    /** 说明文字。 */
    val Caption = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal)
    /** 分组小标题。 */
    val Label = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.2.sp)
    /** 提示、页脚。 */
    val Hint = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal)
    /** 行尾的值。数字等宽对齐,一眼能对出列表里的量级。 */
    val Value = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Normal, fontFeatureSettings = "tnum")
    /** 徽标、标签、极小的计数。小字加一档字重才压得住底色。 */
    val Micro = TextStyle(fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium)
    /** 超大数字:总量、验证码等展示用大数字。 */
    val Display = TextStyle(fontSize = 36.sp, lineHeight = 44.sp, fontWeight = FontWeight.Bold)
}

/** 间距。页面左右留 [Page]。 */
object MikaSpace {
    val S4 = 4.dp
    val S8 = 8.dp
    val S12 = 12.dp
    val S16 = 16.dp
    val S20 = 20.dp
    val S24 = 24.dp
    val Page = 16.dp
}

/** 各类元素的尺寸。 */
object MikaSize {
    val TopBar = 56.dp
    val IconButton = 40.dp
    /** 列表行的最小高度:对齐 iOS 行的紧凑观感,留出触控余量。 */
    val RowMin = 48.dp
    val Button = 52.dp
    val Composer = 52.dp
    val Icon = 22.dp
    /** 列表行左边的图标块,里面的图形是 [TileIcon]。 */
    val Tile = 30.dp
    val TileIcon = 18.dp
    /** 行尾箭头等小图标。 */
    val SmallIcon = 16.dp
    const val IconStroke = 1.7f
}

/** 圆角。 */
object MikaRadius {
    /** 极小:徽标、圆点。 */
    val Micro = 4.dp
    val BubbleTail = 6.dp
    val Tile = 9.dp
    /** 小卡片、图片、芯片。 */
    val Chip = 12.dp
    val Button = 14.dp
    val Card = 16.dp
    val Bubble = 20.dp
    /** 聊天里用户、回答气泡的圆角。 */
    val ChatBubble = 16.dp
    /** 大卡片、对话框、底部弹窗。 */
    val Sheet = 24.dp
}

/** 常用形状;顶层常量,重组时不新建。 */
object MikaShapes {
    val Micro = RoundedCornerShape(MikaRadius.Micro)
    val Card = RoundedCornerShape(MikaRadius.Card)
    val Chip = RoundedCornerShape(MikaRadius.Chip)
    val Sheet = RoundedCornerShape(MikaRadius.Sheet)
    /** 底部弹窗:上面两个角圆、下面直角。 */
    val SheetTop = RoundedCornerShape(topStart = MikaRadius.Bubble, topEnd = MikaRadius.Bubble)
    /** 用户消息气泡:右下角是尾角。 */
    val UserBubble = RoundedCornerShape(MikaRadius.ChatBubble, MikaRadius.ChatBubble, MikaRadius.BubbleTail, MikaRadius.ChatBubble)
    /** PainMod 的回答:左下角是尾角,和用户气泡对称。 */
    val AnswerBubble = RoundedCornerShape(MikaRadius.ChatBubble, MikaRadius.ChatBubble, MikaRadius.ChatBubble, MikaRadius.BubbleTail)
    /** PainMod 连发时后面那几条:和上一条相连的左上角也收小。 */
    val AnswerBubbleJoined = RoundedCornerShape(MikaRadius.BubbleTail, MikaRadius.ChatBubble, MikaRadius.ChatBubble, MikaRadius.BubbleTail)
    val Button = RoundedCornerShape(MikaRadius.Button)
    val Tile = RoundedCornerShape(MikaRadius.Tile)
    /** 输入栏外壳:固定圆角,多行时圆角不变(不像 [Pill] 那样随高度变圆)。 */
    val Composer = RoundedCornerShape(MikaRadius.Sheet)
    val Pill = CircleShape
}
