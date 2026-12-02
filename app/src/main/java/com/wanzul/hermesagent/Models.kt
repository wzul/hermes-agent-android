package com.wanzul.hermesagent

enum class MsgKind { USER, AGENT, TOOL, NOTE, APPROVAL, RULE }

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
    val lastActive: Double,
    /** Workspace the CLI reports for this session — used as the sidebar folder. */
    val group: String = "",
    /** The CLI's Preview column (named profiles); shown under the title. */
    val preview: String = ""
)

enum class Link { DISCONNECTED, CONNECTING, READY, ERROR }
/** Sidebar rows: a folder header, or one session under it. */
sealed class SideRow {
    data class Header(val title: String) : SideRow()
    data class Session(val info: SessionInfo) : SideRow()
}
/** One row of `hermes profile list` — the webapp's Bots roster. */
data class ProfileInfo(
    val name: String,
    val model: String,
    val running: Boolean
) {
    val label: String get() = name.replace("---", " · ").replace('-', ' ')
}