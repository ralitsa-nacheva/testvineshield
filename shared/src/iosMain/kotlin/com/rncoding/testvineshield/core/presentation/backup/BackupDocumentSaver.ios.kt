package com.rncoding.testvineshield.core.presentation.backup

import androidx.compose.runtime.*
import com.rncoding.testvineshield.core.domain.backup.PreparedBackupDocument
import com.rncoding.testvineshield.core.presentation.export.LocalDocumentExportController
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.*
import platform.Foundation.*
import platform.UIKit.*
import platform.darwin.NSObject
import kotlin.coroutines.resume

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun rememberBackupDocumentSaver(): BackupDocumentSaver {
    val host = LocalDocumentExportController.current
    val scope = rememberCoroutineScope()
    return remember(host, scope) {
        object : BackupDocumentSaver {
            private var busy = false
            private var retainedDelegate: UIDocumentPickerDelegateProtocol? = null
            override suspend fun save(document: PreparedBackupDocument, mayWrite: suspend () -> Boolean): BackupSaveResult {
                val task = scope.async {
                    val controller = host
                    if (busy || !validBackupDocument(document) || controller == null ||
                        controller.view.window == null || controller.presentedViewController != null)
                        return@async BackupSaveResult.Failed
                    busy = true
                    val directory = NSTemporaryDirectory() + "vineshield-backup-" + NSUUID().UUIDString
                    var picker: UIDocumentPickerViewController? = null
                    try {
                        if (!mayWrite()) return@async BackupSaveResult.Interrupted
                        val url = withContext(Dispatchers.Default) {
                            val files = NSFileManager.defaultManager
                            check(files.createDirectoryAtPath(directory, true, null, null))
                            // Only authenticated ciphertext is staged. No text conversion or passphrase file.
                            val data = document.content.usePinned {
                                NSData.create(bytes = it.addressOf(0), length = document.content.size.convert())
                            }
                            val path = directory + "/" + document.fileName
                            check(data.writeToFile(path, atomically = true))
                            NSURL.fileURLWithPath(path)
                        }
                        currentCoroutineContext().ensureActive()
                        if (!mayWrite()) return@async BackupSaveResult.Interrupted
                        val activePicker = UIDocumentPickerViewController(forExportingURLs = listOf(url), asCopy = true)
                        activePicker.modalPresentationStyle = UIModalPresentationFullScreen
                        picker = activePicker
                        suspendCancellableCoroutine<BackupSaveResult> { continuation ->
                            val delegate = object : NSObject(), UIDocumentPickerDelegateProtocol {
                                override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
                                    scope.launch {
                                        if (!continuation.isActive) return@launch
                                        val result = try {
                                            if (!mayWrite()) BackupSaveResult.Interrupted
                                            else if (didPickDocumentsAtURLs.isNotEmpty()) BackupSaveResult.Saved
                                            else BackupSaveResult.Failed
                                        } catch (cancelled: CancellationException) {
                                            continuation.cancel(cancelled); throw cancelled
                                        }
                                        catch (_: Exception) { BackupSaveResult.Failed }
                                        if (continuation.isActive) continuation.resume(result)
                                    }
                                }
                                override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
                                    if (continuation.isActive) continuation.resume(BackupSaveResult.Cancelled)
                                }
                            }
                            retainedDelegate = delegate
                            activePicker.delegate = delegate
                            controller.presentViewController(activePicker, animated = true, completion = null)
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { BackupSaveResult.Failed }
                    finally {
                        withContext(NonCancellable + Dispatchers.Main.immediate) {
                            try {
                                val ownPicker = picker
                                if (ownPicker?.presentingViewController != null) ownPicker.dismissViewControllerAnimated(false, completion = null)
                            } finally {
                                retainedDelegate = null
                                try {
                                    withContext(Dispatchers.Default) { NSFileManager.defaultManager.removeItemAtPath(directory, null) }
                                } finally { busy = false }
                            }
                        }
                    }
                }
                return try { task.await() }
                finally { withContext(NonCancellable) { task.cancelAndJoin() } }
            }
        }
    }
}
