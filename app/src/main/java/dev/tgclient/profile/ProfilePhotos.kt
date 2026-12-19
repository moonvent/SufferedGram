package dev.tgclient.profile

import dev.tgclient.ui.grouped
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import dev.tgclient.R
import dev.tgclient.files.FileRepository
import dev.tgclient.td.TdException
import java.io.File
import org.drinkless.tdlib.TdApi

private data class GalleryImage(val photoId: Long?, val file: TdApi.File, val fileIds: Set<Int>)

private fun TdApi.ChatPhoto.galleryImage(): GalleryImage? {
    val sizes = sizes.orEmpty()
    val file = sizes.maxByOrNull { it.width.toLong() * it.height }?.photo ?: return null
    return GalleryImage(id, file, sizes.map { it.photo.id }.toSet())
}

@Composable
internal fun ProfilePhotos(profile: ProfileSession, state: ProfileState, files: FileRepository, onBack: () -> Unit) {
    val current = state.fullPhoto?.galleryImage()
    val fallback = state.chat?.photo?.big ?: state.user?.profilePhoto?.big
    val first = current ?: fallback?.let { GalleryImage(null, it, setOf(it.id)) }
    var history by remember(profile) { mutableStateOf(emptyList<GalleryImage>()) }
    var offset by remember(profile) { mutableIntStateOf(0) }
    var cursor by remember(profile) { mutableLongStateOf(0L) }
    var more by remember(profile) { mutableStateOf(true) }
    var failed by remember(profile) { mutableStateOf(false) }
    var retry by remember(profile) { mutableIntStateOf(0) }
    val images = remember(first, history) {
        listOfNotNull(first) + history.filter { image ->
            first == null || (image.photoId != first.photoId && first.fileIds.none(image.fileIds::contains))
        }
    }
    val pager = rememberPagerState { images.size }
    val nearEnd = pager.currentPage >= (images.size - 2).coerceAtLeast(0)
    val chat = state.chat
    LaunchedEffect(chat?.type, nearEnd, offset, cursor, retry) {
        if (chat == null || !nearEnd || !more) return@LaunchedEffect
        failed = false
        try {
            val userId = chat.userId
            val photos = if (userId != null) {
                val batch = profile.userPhotos(userId, offset)
                more = batch.photos.isNotEmpty() && offset + batch.photos.size < batch.totalCount
                offset += batch.photos.size
                batch.photos.asList()
            } else {
                val batch = profile.chatPhotos(cursor)
                more = batch.nextFromMessageId != 0L && batch.nextFromMessageId != cursor
                cursor = batch.nextFromMessageId
                batch.messages.mapNotNull { (it.content as? TdApi.MessageChatChangePhoto)?.photo }
            }
            history = (history + photos.mapNotNull { it.galleryImage() }).distinctBy { it.photoId }
        } catch (_: TdException) {
            failed = true
        }
    }

    val title = if (images.size > 1) stringResource(R.string.profile_photo_count, (pager.currentPage + 1).grouped(), images.size.grouped())
    else stringResource(R.string.profile_photo)
    Scaffold(topBar = { ProfileTopBar(title, onBack) }) { insets ->
        Box(Modifier.fillMaxSize().padding(insets).background(MaterialTheme.colorScheme.surfaceContainerLow)) {
            HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
                images.getOrNull(page)?.let { GalleryPage(it.file, files) }
            }
            if (failed) {
                Column(Modifier.align(Alignment.BottomCenter).background(MaterialTheme.colorScheme.surface).padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(stringResource(R.string.profile_photo_error))
                    TextButton(onClick = { retry++ }) { Text(stringResource(R.string.retry)) }
                }
            }
        }
    }
}

@Composable
private fun GalleryPage(file: TdApi.File, files: FileRepository) {
    val path by remember(files, file.id) { files.localPath(file.id) }.collectAsStateWithLifecycle()
    LaunchedEffect(files, file.id) {
        files.track(file)
        if (files.localPath(file.id).value == null) files.loadVisible(file.id)
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val local = path
        if (local == null) CircularProgressIndicator()
        else AsyncImage(
            model = remember(local) { File(local) }, contentDescription = stringResource(R.string.profile_photo),
            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit,
            onError = { files.invalidateMissing(file.id, local) }
        )
    }
}
