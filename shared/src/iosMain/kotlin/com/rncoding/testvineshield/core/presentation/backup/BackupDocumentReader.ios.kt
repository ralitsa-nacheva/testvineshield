package com.rncoding.testvineshield.core.presentation.backup

import androidx.compose.runtime.*
import com.rncoding.testvineshield.core.presentation.export.LocalDocumentExportController
import kotlinx.cinterop.*
import kotlinx.coroutines.*
import platform.Foundation.*
import platform.UIKit.*
import platform.UniformTypeIdentifiers.UTTypeData
import platform.darwin.NSObject
import kotlin.coroutines.resume

@OptIn(ExperimentalForeignApi::class)
@Composable
internal actual fun rememberBackupDocumentReader(): BackupDocumentReader {
    val host=LocalDocumentExportController.current
    val scope=rememberCoroutineScope()
    return remember(host,scope) {
        object: ProgressBackupDocumentReader {
            private var busy=false
            private var retainedDelegate: UIDocumentPickerDelegateProtocol?=null
            override suspend fun readWithProgress(mayRead: () -> Boolean, onReading: () -> Unit): BackupReadResult {
                var ownedBytes: ByteArray?=null
                var delivered=false
                val task=scope.async {
                    val controller=host
                    if(busy || controller==null || controller.view.window==null || controller.presentedViewController!=null)
                        return@async BackupReadResult.Failed
                    busy=true
                    var picker: UIDocumentPickerViewController?=null
                    try {
                        if(!mayRead()) return@async BackupReadResult.Interrupted
                        // The OS imports a copy of ciphertext. Never open/edit the original archive in place.
                        val activePicker=UIDocumentPickerViewController(forOpeningContentTypes=listOf(UTTypeData),asCopy=true)
                        activePicker.allowsMultipleSelection=false
                        activePicker.modalPresentationStyle=UIModalPresentationFullScreen
                        picker=activePicker
                        val url=suspendCancellableCoroutine<NSURL?> { continuation ->
                            val delegate=object: NSObject(),UIDocumentPickerDelegateProtocol {
                                override fun documentPicker(controller: UIDocumentPickerViewController,didPickDocumentsAtURLs: List<*>) {
                                    if(continuation.isActive) continuation.resume(didPickDocumentsAtURLs.singleOrNull() as? NSURL)
                                }
                                override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
                                    if(continuation.isActive) continuation.resume(null)
                                }
                            }
                            retainedDelegate=delegate;activePicker.delegate=delegate
                            controller.presentViewController(activePicker,animated=true,completion=null)
                        } ?: return@async BackupReadResult.Cancelled
                        if(!mayRead()) return@async BackupReadResult.Interrupted
                        currentCoroutineContext().ensureActive()
                        onReading()
                        val bytes=withContext(Dispatchers.Default) {
                            val context=currentCoroutineContext()
                            val scoped=url.startAccessingSecurityScopedResource()
                            try {
                                var loaded: ByteArray?=null
                                var failure: Exception?=null
                                NSFileCoordinator(filePresenter=null).coordinateReadingItemAtURL(url,options=0uL,error=null) { selected ->
                                    // Do not propagate Kotlin exceptions across the Objective-C accessor boundary.
                                    try {
                                        val input=NSInputStream.inputStreamWithURL(requireNotNull(selected)) ?: error("No input stream")
                                        input.open()
                                        try {
                                            loaded=readBackupDocumentBytes(mayRead,{ context.ensureActive() },{ buffer ->
                                                val count=buffer.usePinned { input.read(it.addressOf(0).reinterpret(),maxLength=buffer.size.convert()) }
                                                if(count<0) error("Input read failed")
                                                if(count==0L) -1 else count.toInt()
                                            }).also {ownedBytes=it}
                                        } finally {input.close()}
                                    } catch(error: Exception) {failure=error}
                                }
                                failure?.let {throw it}
                                loaded ?: error("File coordination failed")
                            } finally {if(scoped) url.stopAccessingSecurityScopedResource()}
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
                        withContext(NonCancellable + Dispatchers.Main.immediate) {
                            try {if(picker?.presentingViewController!=null) picker?.dismissViewControllerAnimated(false,completion=null)}
                            finally {retainedDelegate=null;busy=false}
                        }
                    }
                }
                return try {task.await().also {delivered=it is BackupReadResult.Selected}}
                finally {withContext(NonCancellable) {task.cancelAndJoin();if(!delivered) ownedBytes?.fill(0)}}
            }
        }
    }
}
