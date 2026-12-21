package cn.com.dcsgo.mihx.ui.components

internal fun isDuplicatePlaylistName(name: String, existingNames: Collection<String>): Boolean {
    val normalized = name.trim()
    return normalized.isNotEmpty() && existingNames.any { it.trim().equals(normalized, ignoreCase = true) }
}
