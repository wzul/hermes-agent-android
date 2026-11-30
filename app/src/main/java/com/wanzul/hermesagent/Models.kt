package com.wanzul.hermesagent

enum class MsgKind { USER, AGENT, TOOL, NOTE, APPROVAL }

data class UiMsg(
    val key: Long,
    val kind: MsgKind,
    val text: String = "",
    val tool: String = "",
    val preview: String = "",
    val state: Int = 0,          // TOOL: 0 running, 1 ok, 2 failed
    val streaming: Boolean = false,
    val runId: String = "",      // APPROVAL
    val requestId: String = "",
    val choices: List<String> = emptyList()
)

data class SessionInfo(
    val id: String,
    val title: String,
    val subtitle: String,
    val lastActive: Double
)

enum class Link { DISCONNECTED, CONNECTING, READY, ERROR }
