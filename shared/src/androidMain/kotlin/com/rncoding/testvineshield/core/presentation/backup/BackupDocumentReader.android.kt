package com.rncoding.testvineshield.core.presentation.backup

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*

@Composable
internal actual fun rememberBackupDocumentReader(): BackupDocumentReader {
    val resolver=LocalContext.current.contentResolver
    val scope=rememberCoroutineScope()
    var pending by remember { mutableStateOf<CompletableDeferred<Uri?>?>(null) }
    var busy by remember { mutableStateOf(false) }
    // No URI/file/passphrase is saved. Orphan activity results cannot feed a newer request.
    var pickerInFlight by rememberSaveable { mutableStateOf(false) }
    val launcher=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val request=pending;pending=null;pickerInFlight=false;request?.complete(uri)
    }
    return remember(resolver,scope,launcher) {
        object: ProgressBackupDocumentReader {
            override suspend fun readWithProgress(mayRead: () -> Boolean, onReading: () -> Unit): BackupReadResult {
                var ownedBytes: ByteArray?=null
                var delivered=false
                val task=scope.async {
                    if(busy || pickerInFlight || pending!=null) return@async BackupReadResult.Failed
                    busy=true
                    val selection=CompletableDeferred<Uri?>();pending=selection
                    var launched=false
                    try {
                        if(!mayRead()) return@async BackupReadResult.Interrupted
                        pickerInFlight=true
                        launcher.launch(arrayOf("*/*"));launched=true
                        val uri=selection.await() ?: return@async BackupReadResult.Cancelled
                        if(!mayRead()) return@async BackupReadResult.Interrupted
                        currentCoroutineContext().ensureActive()
                        onReading()
                        val bytes=withContext(Dispatchers.IO) {
                            val context=currentCoroutineContext()
                            val stream=resolver.openInputStream(uri) ?: error("No input stream")
                            stream.use { input -> readBackupDocumentBytes(mayRead,{ context.ensureActive() },{ input.read(it) }).also { ownedBytes=it } }
                        }
                        currentCoroutineContext().ensureActive()
                        if(!mayRead()) {bytes.fill(0);return@async BackupReadResult.Interrupted}
                        BackupReadResult.Selected(bytes)
                    } catch(cancelled: CancellationException) {throw cancelled}
                    catch(_: BackupReadRevoked) {BackupReadResult.Interrupted}
                    catch(_: BackupReadTooLarge) {BackupReadResult.TooLarge}
                    catch(_: BackupReadInvalid) {BackupReadResult.InvalidData}
                    catch(_: Exception) {BackupReadResult.Failed}
                    finally {
                        withContext(NonCancellable) {
                            if(pending===selection) {
                                if(!launched) {pending=null;pickerInFlight=false} else selection.cancel()
                            }
                            busy=false
                        }
                    }
                }
                return try {task.await().also {delivered=it is BackupReadResult.Selected}}
                finally {withContext(NonCancellable) {task.cancelAndJoin();if(!delivered) ownedBytes?.fill(0)}}
            }
        }
    }
}
