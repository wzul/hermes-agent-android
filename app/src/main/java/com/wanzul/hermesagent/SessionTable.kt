package com.wanzul.hermesagent

/**
 * Parser for the fixed-width `hermes sessions list` table.
 *
 * The middle column is "Workspace" for the default profile and "Preview" for a
 * named profile, so column offsets are read from the header rather than assumed.
 * Extracted from the controller so it can be tested against real output.
 */
object SessionTable {

    fun parse(text: String, groupLabel: String): List<SessionInfo> {
        val lines = text.lines().filter { it.isNotBlank() }
        val header = lines.firstOrNull { it.trimStart().startsWith("Title") } ?: return emptyList()

        val previewIndex = header.indexOf("Preview")
        val workspaceIndex = header.indexOf("Workspace")
        val middleIsPreview = previewIndex >= 0
        val previewStart = if (middleIsPreview) previewIndex else workspaceIndex
        val lastActiveStart = header.indexOf("Last Active")
        val idStart = header.lastIndexOf("ID")
        val aligned = previewStart > 0 && lastActiveStart > previewStart && idStart > lastActiveStart

        val out = ArrayList<SessionInfo>()
        for (raw in lines) {
            val line = raw.trimEnd()
            if (line.startsWith("Title")) continue
            if (line.startsWith("─") || line.startsWith("—")) continue
            if (line.contains("more not shown")) continue

            val id: String
            val title: String
            val middle: String
            val whenText: String
            if (aligned && line.length > idStart) {
                id = line.substring(idStart).trim()
                title = line.substring(0, previewStart).trim()
                middle = line.substring(previewStart, lastActiveStart).trim()
                whenText = line.substring(lastActiveStart, idStart).trim()
            } else {
                val parts = line.trim().split(Regex("\\s{2,}")).filter { it.isNotBlank() }
                if (parts.size < 2) continue
                id = line.trim().split(Regex("\\s+")).last()
                title = parts[0]
                middle = parts.getOrNull(1).orEmpty()
                whenText = parts.getOrNull(2).orEmpty()
            }
            if (id.length < 6 || id.contains(" ")) continue
            out.add(
                SessionInfo(
                    id = id,
                    title = title.ifBlank { id },
                    subtitle = whenText.ifBlank { "session" },
                    lastActive = 0.0,
                    group = groupLabel,
                    preview = if (aligned && middleIsPreview) middle else ""
                )
            )
        }
        return out
    }
}