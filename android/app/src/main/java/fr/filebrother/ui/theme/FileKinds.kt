package fr.filebrother.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.luminance
import fr.filebrother.data.net.Entry

enum class FileKind(val icon: ImageVector, val color: Color) {
    Folder(Icons.Rounded.Folder, Color(0xFFFFA726)),
    Image(Icons.Rounded.Image, Color(0xFFEC407A)),
    Pdf(Icons.Rounded.PictureAsPdf, Color(0xFFE53935)),
    Text(Icons.AutoMirrored.Rounded.Article, Color(0xFF42A5F5)),
    Code(Icons.Rounded.Code, Color(0xFF5C6BC0)),
    Audio(Icons.Rounded.Audiotrack, Color(0xFFAB47BC)),
    Video(Icons.Rounded.Movie, Color(0xFF26A69A)),
    Sheet(Icons.Rounded.TableChart, Color(0xFF43A047)),
    Archive(Icons.Rounded.FolderZip, Color(0xFF8D6E63)),
    Other(Icons.Rounded.InsertDriveFile, Color(0xFF78909C)),
}

private val codeExt = setOf("kt", "java", "go", "py", "js", "ts", "c", "h", "cpp", "rs", "sh", "json", "xml", "yaml", "yml", "toml", "html", "css", "sql", "gradle", "kts")
private val textExt = setOf("txt", "md", "log", "csv", "ini", "conf", "cfg", "srt", "nfo", "rtf", "env", "properties")
private val archiveExt = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "zst", "apk", "iso")
private val sheetExt = setOf("xls", "xlsx", "ods", "numbers")

fun Entry.kind(): FileKind {
    if (isDir) return FileKind.Folder
    val ext = name.substringAfterLast('.', "").lowercase()
    return when {
        mime == "application/pdf" || ext == "pdf" -> FileKind.Pdf
        mime.startsWith("image/") -> FileKind.Image
        mime.startsWith("video/") -> FileKind.Video
        mime.startsWith("audio/") -> FileKind.Audio
        ext in codeExt -> FileKind.Code
        ext in sheetExt -> FileKind.Sheet
        ext in archiveExt -> FileKind.Archive
        ext in textExt || mime.startsWith("text/") -> FileKind.Text
        else -> FileKind.Other
    }
}

/** Images the server can thumbnail. */
fun Entry.hasThumb(): Boolean =
    !isDir && name.substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg", "png", "gif", "webp")

/** Text-like files we preview in-app. */
fun Entry.isTextPreviewable(): Boolean = kind() == FileKind.Text || kind() == FileKind.Code

@Composable
fun KindTile(kind: FileKind, size: Dp = 44.dp, modifier: Modifier = Modifier) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.3f
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.32f))
            .background(kind.color.copy(alpha = if (dark) 0.24f else 0.16f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(kind.icon, contentDescription = null, tint = kind.color, modifier = Modifier.size(size * 0.56f))
    }
}
