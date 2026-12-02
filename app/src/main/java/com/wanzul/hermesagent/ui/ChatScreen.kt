package com.wanzul.hermesagent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wanzul.hermesagent.Link
import com.wanzul.hermesagent.MsgKind
import com.wanzul.hermesagent.UiMsg

/** Everything the chat surface needs; the activity copies values in as they arrive. */
data class ChatUiState(
    val messages: List<UiMsg> = emptyList(),
    val busy: Boolean = false,
    val link: Link = Link.DISCONNECTED,
    val statusLine: String = "disconnected",
    val model: String = "",
    val error: String? = null,
    val attachment: String? = null,
    val loading: Boolean = false,
    val draft: String = "",
    val draftTick: Int = 0,
    /** Live activity while a turn runs: "thinking", "tool · read_file", "writing". */
    val activity: String = "",
    val busySince: Long = 0L
)

/** A transcript row after grouping: one message, or a run of tool calls. */
private sealed interface Row {
    data class Msg(val msg: UiMsg, val joinAbove: Boolean, val joinBelow: Boolean) : Row
    data class Tools(val key: Long, val tools: List<UiMsg>) : Row
}

/** Consecutive tool calls collapse into one band; two or more is where a turn drowns. */
private fun groupRows(list: List<UiMsg>): List<Row> {
    val out = ArrayList<Row>()
    var i = 0
    while (i < list.size) {
        val msg = list[i]
        if (msg.kind == MsgKind.TOOL) {
            var j = i
            while (j < list.size && list[j].kind == MsgKind.TOOL) j++
            val run = list.subList(i, j)
            if (run.size == 1) {
                out.add(Row.Msg(run[0], false, false))
            } else {
                out.add(Row.Tools(run[0].key, run.toList()))
            }
            i = j
        } else {
            val prev = list.getOrNull(i - 1)
            val next = list.getOrNull(i + 1)
            out.add(
                Row.Msg(
                    msg,
                    joinAbove = msg.kind == MsgKind.USER && prev?.kind == MsgKind.USER,
                    joinBelow = msg.kind == MsgKind.USER && next?.kind == MsgKind.USER
                )
            )
            i++
        }
    }
    return out
}

@Composable
fun ChatScreen(
    state: ChatUiState,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    onAttach: () -> Unit,
    onClearAttachment: () -> Unit,
    onSettings: () -> Unit,
    onLongPress: (UiMsg) -> Unit,
    onDraftChange: (String) -> Unit
) {
    val listState = rememberLazyListState()
    val focus = remember { FocusRequester() }
    val rows = remember(state.messages) { groupRows(state.messages) }

    // Follow the tail: a new row, or the running one growing, scrolls into view.
    val tail = state.messages.lastOrNull()
    LaunchedEffect(state.messages.size, tail?.text?.length, tail?.preview?.length) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.lastIndex)
        }
    }
    LaunchedEffect(state.draftTick) {
        if (state.draftTick > 0) runCatching { focus.requestFocus() }
    }

    Column(Modifier.fillMaxSize().background(ink.canvas)) {
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (state.loading) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxSize(),
                    color = ink.accent,
                    trackColor = Color.Transparent
                )
            }
        }

        if (state.messages.isEmpty()) {
            EmptyThread(Modifier.weight(1f))
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = 16.dp, end = 16.dp, top = 8.dp, bottom = 6.dp
                )
            ) {
                itemsIndexed(rows, key = { _, row ->
                    when (row) {
                        is Row.Msg -> row.msg.key
                        is Row.Tools -> -row.key
                    }
                }) { _, row ->
                    when (row) {
                        is Row.Msg -> MessageRow(
                            msg = row.msg,
                            joinAbove = row.joinAbove,
                            joinBelow = row.joinBelow,
                            onLongPress = onLongPress,
                            onTap = {
                                if (row.msg.kind == MsgKind.USER && row.msg.state == 2) onSend("")
                            }
                        )
                        is Row.Tools -> ToolGroupRow(row)
                    }
                }
                if (state.busy) {
                    item(key = "activity") { ActivityRow(state) }
                }
            }
        }

        state.error?.let { detail ->
            Row(
                Modifier.fillMaxWidth()
                    .clickable { onSettings() }
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Text(
                    detail.ifBlank { "connection failed" },
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = ink.negative
                )
            }
        }

        Divider(color = ink.canvasWeak, thickness = 1.dp)

        Composer(
            state = state,
            focus = focus,
            onSend = onSend,
            onStop = onStop,
            onAttach = onAttach,
            onClearAttachment = onClearAttachment,
            onDraftChange = onDraftChange
        )
    }
}

@Composable
private fun EmptyThread(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("hermes", color = ink.textWeak, fontSize = 15.sp)
            Spacer(Modifier.height(6.dp))
            Text(
                "over ssh",
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                color = ink.textTertiary
            )
        }
    }
}

@Composable
private fun Composer(
    state: ChatUiState,
    focus: FocusRequester,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    onAttach: () -> Unit,
    onClearAttachment: () -> Unit,
    onDraftChange: (String) -> Unit
) {
    Column(Modifier.imePadding().navigationBarsPadding()) {
        state.attachment?.let { name ->
            Row(
                Modifier.padding(start = 16.dp, top = 8.dp)
                    .background(ink.userBubble, RoundedCornerShape(10.dp))
                    .clickable { onClearAttachment() }
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text("image · $name  ✕", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = ink.textWeak)
            }
        }

        Surface(
            color = ink.canvasWeak,
            shape = RoundedCornerShape(22.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Row(
                Modifier.padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                Box(
                    Modifier.size(36.dp).clickable { onAttach() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Attach image", tint = ink.textWeak, modifier = Modifier.size(18.dp))
                }

                Box(Modifier.weight(1f).padding(vertical = 8.dp)) {
                    if (state.draft.isEmpty()) {
                        Text(
                            "ask hermes…",
                            fontSize = 15.sp,
                            color = ink.textTertiary,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }
                    BasicTextField(
                        value = state.draft,
                        onValueChange = onDraftChange,
                        textStyle = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, color = ink.text),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(ink.accent),
                        maxLines = 6,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                            imeAction = ImeAction.Send
                        ),
                        keyboardActions = KeyboardActions(onSend = {
                            if (state.draft.isNotBlank()) onSend(state.draft)
                        }),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp).focusRequester(focus)
                    )
                }

                Box(
                    Modifier.size(36.dp)
                        .background(ink.accent, CircleShape)
                        .clickable { if (state.busy) onStop() else if (state.draft.isNotBlank()) onSend(state.draft) },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        if (state.busy) Icons.Default.Clear else Icons.Default.Send,
                        contentDescription = if (state.busy) "Stop" else "Send",
                        tint = ink.onAccent,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "●",
                fontSize = 7.sp,
                color = when (state.link) {
                    Link.READY -> ink.positive
                    Link.CONNECTING -> ink.accent
                    Link.ERROR -> ink.negative
                    Link.DISCONNECTED -> ink.textTertiary
                }
            )
            Spacer(Modifier.size(6.dp))
            Text(
                state.statusLine.ifBlank { state.model.ifBlank { "hermes" } },
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                color = ink.textTertiary,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun MessageRow(
    msg: UiMsg,
    joinAbove: Boolean,
    joinBelow: Boolean,
    onLongPress: (UiMsg) -> Unit,
    onTap: () -> Unit
) {
    when (msg.kind) {
        MsgKind.USER -> UserBubble(msg, joinAbove, joinBelow, onLongPress, onTap)
        MsgKind.AGENT -> AgentBlock(msg, onLongPress)
        MsgKind.TOOL -> ToolRow(msg)
        MsgKind.RULE -> RuleRow(msg.text)
        MsgKind.NOTE -> Text(
            msg.text,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = ink.textTertiary,
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
        )
        MsgKind.APPROVAL -> ApprovalBlock(msg)
    }
}

@Composable
private fun UserBubble(
    msg: UiMsg,
    joinAbove: Boolean,
    joinBelow: Boolean,
    onLongPress: (UiMsg) -> Unit,
    onTap: () -> Unit
) {
    val shape = RoundedCornerShape(
        topStart = 18.dp,
        topEnd = if (joinAbove) 6.dp else 18.dp,
        bottomEnd = if (joinBelow) 6.dp else 18.dp,
        bottomStart = 18.dp
    )
    Row(
        Modifier.fillMaxWidth().padding(top = if (joinAbove) 3.dp else 12.dp),
        horizontalArrangement = Arrangement.End
    ) {
        Box(
            Modifier
                .widthIn(max = 288.dp)
                .background(ink.userBubble, shape)
                .combinedClickable(onClick = onTap, onLongClick = { onLongPress(msg) })
                .padding(horizontal = 13.dp, vertical = 9.dp)
        ) {
            Column {
                if (msg.text.isNotBlank()) {
                    Text(msg.text, fontSize = 15.sp, lineHeight = 21.sp, color = ink.text)
                }
                if (msg.state == 2) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "not sent — tap to retry",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = ink.negative
                    )
                } else if (msg.state == 1) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "waiting for network…",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = ink.textWeak
                    )
                }
            }
        }
    }
}

@Composable
private fun AgentBlock(msg: UiMsg, onLongPress: (UiMsg) -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(top = 10.dp)
    ) {
        Text(
            "HERMES",
            fontFamily = FontFamily.Monospace,
            fontSize = 9.sp,
            letterSpacing = 0.8.sp,
            color = ink.textTertiary
        )
        Spacer(Modifier.height(4.dp))
        RichText(
            msg.text,
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = {}, onLongClick = { onLongPress(msg) })
        )
    }
}

/** Splits fenced code out of the message so code sits on its own band, as the reference does. */
@Composable
private fun RichText(text: String, modifier: Modifier = Modifier) {
    val parts = remember(text) { text.split("```") }
    Column(modifier) {
        parts.forEachIndexed { index, part ->
            if (index % 2 == 1) {
                val body = part.substringAfter('\n', part).trimEnd()
                Surface(
                    color = ink.codeBand,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
                ) {
                    Text(
                        body,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = ink.bodyText,
                        modifier = Modifier.fillMaxWidth().padding(10.dp)
                    )
                }
            } else if (part.isNotBlank()) {
                Text(
                    inlineFormat(part.trim(), ink),
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                    color = ink.bodyText
                )
            }
        }
    }
}

/** **bold** and `inline code` only — anything fancier belongs in a fenced block. */
private fun inlineFormat(raw: String, p: Palette) = buildAnnotatedString {
    var i = 0
    while (i < raw.length) {
        when {
            raw.startsWith("**", i) -> {
                val end = raw.indexOf("**", i + 2)
                if (end > 0) {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = p.text)) {
                        append(raw.substring(i + 2, end))
                    }
                    i = end + 2
                } else {
                    append(raw[i]); i++
                }
            }
            raw[i] == '`' -> {
                val end = raw.indexOf('`', i + 1)
                if (end > 0) {
                    withStyle(SpanStyle(fontFamily = FontFamily.Monospace, color = p.accent)) {
                        append(raw.substring(i + 1, end))
                    }
                    i = end + 1
                } else {
                    append(raw[i]); i++
                }
            }
            else -> {
                append(raw[i]); i++
            }
        }
    }
}

@Composable
private fun ToolRow(msg: UiMsg) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            when (msg.state) {
                1 -> "✓"
                2 -> "✕"
                else -> "•"
            },
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            color = when (msg.state) {
                1 -> ink.positive
                2 -> ink.negative
                else -> ink.accent
            }
        )
        Spacer(Modifier.size(8.dp))
        Text(
            msg.tool.ifBlank { "tool" },
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            color = ink.textWeak
        )
        if (msg.preview.isNotBlank()) {
            Spacer(Modifier.size(8.dp))
            Text(
                msg.preview,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = ink.textTertiary,
                maxLines = 2,
                modifier = Modifier.weight(1f)
            )
        }
        if (msg.text.isNotBlank()) {
            Spacer(Modifier.size(8.dp))
            Text(
                msg.text,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                color = ink.textTertiary
            )
        }
    }
}

/**
 * The CLI protocol sends nothing while the model thinks, so this row is the only sign of
 * life: it ticks every second and names the last thing that happened.
 */
@Composable
private fun ActivityRow(state: ChatUiState) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.busySince) {
        while (true) {
            now = System.currentTimeMillis()
            kotlinx.coroutines.delay(1_000)
        }
    }
    val elapsed = if (state.busySince > 0) {
        ((now - state.busySince).coerceAtLeast(0) / 1000).toString()
    } else "0"

    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("●", fontFamily = FontFamily.Monospace, fontSize = 8.sp, color = ink.accent)
        Spacer(Modifier.size(8.dp))
        Text(
            state.activity.ifBlank { "working" },
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            color = ink.textWeak
        )
        Spacer(Modifier.size(8.dp))
        Text(
            "${elapsed}s",
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            color = ink.textTertiary
        )
    }
}

/** "4 tools · 3.2s" — tap to see the individual calls. */
@Composable
private fun ToolGroupRow(group: Row.Tools) {
    var open by androidx.compose.runtime.saveable.rememberSaveable(group.key) {
        mutableStateOf(false)
    }
    val running = group.tools.firstOrNull { it.state == 0 }
    val failed = group.tools.count { it.state == 2 }
    val seconds = group.tools.sumOf { parseSeconds(it.text) }

    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth()
                .clickable { open = !open }
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                if (running != null) "•" else if (failed > 0) "✕" else "✓",
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = when {
                    running != null -> ink.accent
                    failed > 0 -> ink.negative
                    else -> ink.positive
                }
            )
            Spacer(Modifier.size(8.dp))
            Text(
                if (running != null) {
                    "${running.tool} running…"
                } else {
                    "${group.tools.size} tools" + if (failed > 0) " · $failed failed" else ""
                },
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = ink.textWeak
            )
            if (seconds > 0 && running == null) {
                Spacer(Modifier.size(8.dp))
                Text(
                    "%.1fs".format(seconds),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = ink.textTertiary
                )
            }
            Spacer(Modifier.weight(1f))
            Text(
                if (open) "▾" else "▸",
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = ink.textTertiary
            )
        }
        if (open) {
            group.tools.forEach { tool ->
                Row(Modifier.padding(start = 14.dp)) {
                    ToolRow(tool)
                }
            }
        }
    }
}

/** Tool rows carry their own "1.2s" label; the band sums them. */
private fun parseSeconds(label: String): Double =
    label.removeSuffix("s").toDoubleOrNull() ?: 0.0

@Composable
private fun RuleRow(label: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Divider(Modifier.weight(1f), color = ink.border.copy(alpha = 0.5f), thickness = 1.dp)
        Text(
            label,
            fontFamily = FontFamily.Monospace,
            fontSize = 9.sp,
            color = ink.textTertiary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 10.dp)
        )
        Divider(Modifier.weight(1f), color = ink.border.copy(alpha = 0.5f), thickness = 1.dp)
    }
}

@Composable
private fun ApprovalBlock(msg: UiMsg) {
    Column(
        Modifier.fillMaxWidth()
            .padding(vertical = 8.dp)
            .border(1.dp, ink.border, RoundedCornerShape(12.dp))
            .padding(12.dp)
    ) {
        Text(
            "approval requested",
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            color = ink.accent
        )
        Spacer(Modifier.height(6.dp))
        Text(msg.text, fontSize = 14.sp, lineHeight = 20.sp, color = ink.bodyText)
        Spacer(Modifier.height(6.dp))
        Text(
            "ssh turns are non-interactive — approve on the host",
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            color = ink.textTertiary
        )
    }
}