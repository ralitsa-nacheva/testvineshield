package com.rncoding.testvineshield.core.presentation.backup

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import com.rncoding.testvineshield.core.domain.backup.PreparedBackupDocument
import kotlinx.coroutines.*

@Composable
actual fun rememberBackupDocumentSaver(): BackupDocumentSaver {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<CompletableDeferred<Uri?>?>(null) }
    var busy by remember { mutableStateOf(false) }
    // Only a boolean is saved. After recreation, no new request may consume an older result.
    var pickerInFlight by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val request = pending
        pending = null
        pickerInFlight = false
        if (request != null && !request.complete(uri) && uri != null) scope.launch(Dispatchers.IO) {
            // A late cancelled picker result cannot be reused by a newer request.
            try { DocumentsContract.deleteDocument(resolver, uri) } catch (_: Exception) { }
        }
    }
    return remember(resolver, scope, launcher) {
        object : BackupDocumentSaver {
            override suspend fun save(document: PreparedBackupDocument, mayWrite: suspend () -> Boolean): BackupSaveResult {
                val task = scope.async {
                    if (busy || pickerInFlight || pending != null || !validBackupDocument(document)) return@async BackupSaveResult.Failed
                    busy = true
                    val selection = CompletableDeferred<Uri?>()
                    pending = selection
                    var destination: Uri? = null
                    var completed = false
                    var launched = false
                    try {
                        if (!mayWrite()) return@async BackupSaveResult.Interrupted
                        pickerInFlight = true
                        launcher.launch(document.fileName)
                        launched = true
                        val selected = selection.await() ?: return@async BackupSaveResult.Cancelled
                        destination = selected
                        withContext(Dispatchers.IO) {
                            currentCoroutineContext().ensureActive()
                            if (!mayWrite()) throw BackupWriteRevoked()
                            val output = resolver.openOutputStream(selected, "w") ?: error("No output stream.")
                            output.use { stream ->
                                writeBackupChunks(document.content, mayWrite,
                                    { bytes, offset, count -> stream.write(bytes, offset, count) }, { stream.flush() })
                            }
                            if (!mayWrite()) throw BackupWriteRevoked()
                        }
                        completed = true
                        BackupSaveResult.Saved
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: BackupWriteRevoked) { BackupSaveResult.Interrupted }
                    catch (_: Exception) { BackupSaveResult.Failed }
                    finally {
                        // Anchor all cleanup to a non-cancellable Main context. Returning from IO
                        // to an already-cancelled task must not skip the busy/pending reset.
                        withContext(NonCancellable) {
                            try {
                                if (pending === selection) {
                                    if (!launched) { pending = null; pickerInFlight = false } else selection.cancel()
                                }
                                val uri = destination
                                if (!completed && uri != null) withContext(Dispatchers.IO) {
                                    try { DocumentsContract.deleteDocument(resolver, uri) } catch (_: Exception) { }
                                }
                            } finally { busy = false }
                        }
                    }
                }
                return try { task.await() }
                finally { withContext(NonCancellable) { task.cancelAndJoin() } }
            }
        }
    }
}
