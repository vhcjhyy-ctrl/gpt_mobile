package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.Manifest
import android.content.pm.PackageManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import dev.chungjungsoo.gptmobile.data.nefertiti.NefertitiProvisioningInfo
import dev.chungjungsoo.gptmobile.data.nefertiti.NefertitiLiveCallController
import dev.chungjungsoo.gptmobile.data.nefertiti.NefertitiRelayClient
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
fun NefertitiConnectionDialog(
    onDismiss: () -> Unit,
    isDefaultTextMode: Boolean = false,
    canEnableDefaultTextMode: Boolean = true,
    canChangeDefaultTextMode: Boolean = true,
    onDefaultTextModeChange: (Boolean) -> Unit = {},
    onVoiceTurnCompleted: (String, String) -> Unit = { _, _ -> },
    conversationId: String = "default"
) {
    val context = LocalContext.current
    val client = remember(context) { NefertitiRelayClient(context) }
    val provisioningResult = remember(client) {
        runCatching { client.provisioningInfo() }
    }
    val provisioningInfo: NefertitiProvisioningInfo? = provisioningResult.getOrNull()
    val transcript = remember(client) { mutableStateListOf<NefertitiRelayTranscriptEntry>() }
    var pendingVoiceUserTranscript by remember { mutableStateOf("") }
    var voiceTurnSaved by remember { mutableStateOf(false) }
    var callBusy by remember { mutableStateOf(false) }
    var recordingVoice by remember { mutableStateOf(false) }
    var callStatus by remember { mutableStateOf<String?>(null) }
    var liveCallJob by remember { mutableStateOf<Job?>(null) }
    val stopVoiceRecording = remember { AtomicBoolean(false) }
    val scope = rememberCoroutineScope()
    val liveCallController = remember(context, client) { NefertitiLiveCallController(context, client) }
    val startVoiceMessage: () -> Unit = {
        val info = provisioningInfo
        if (info == null) {
            callStatus = "أنشئ هوية الجهاز أولًا."
        } else {
            callBusy = true
            recordingVoice = true
            voiceTurnSaved = false
            pendingVoiceUserTranscript = ""
            stopVoiceRecording.set(false)
            callStatus = "جارٍ تسجيل الرسالة الصوتية…"
            liveCallJob = scope.launch {
                try {
                    liveCallController.sendVoiceMessage(
                        chatId = "android-${info.deviceId}-${conversationId}",
                        shouldStopRecording = { stopVoiceRecording.get() },
                        onRecordingStopped = {
                            recordingVoice = false
                            callStatus = "تم التسجيل. جارٍ إرسال الرسالة وانتظار رد نفرتيتي…"
                        },
                        onTranscript = { isUser, text ->
                            transcript.add(NefertitiRelayTranscriptEntry(isUser = isUser, text = text))
                            if (isUser) {
                                pendingVoiceUserTranscript = listOf(pendingVoiceUserTranscript, text)
                                    .filter { it.isNotBlank() }
                                    .joinToString(" ")
                            } else {
                                val userText = pendingVoiceUserTranscript.ifBlank { "رسالة صوتية" }
                                onVoiceTurnCompleted(userText, text)
                                voiceTurnSaved = true
                                pendingVoiceUserTranscript = ""
                            }
                        },
                        onTurnEnded = {
                            if (!voiceTurnSaved) {
                                onVoiceTurnCompleted(
                                    pendingVoiceUserTranscript.ifBlank { "رسالة صوتية" },
                                    "رد صوتي من نفرتيتي"
                                )
                                voiceTurnSaved = true
                                pendingVoiceUserTranscript = ""
                            }
                        },
                        onStatus = { status -> callStatus = status }
                    )
                } catch (error: Exception) {
                    callStatus = error.message ?: "تعذر إرسال الرسالة الصوتية."
                } finally {
                    recordingVoice = false
                    callBusy = false
                    liveCallJob = null
                }
            }
        }
    }
    val currentLiveCallJob by rememberUpdatedState(liveCallJob)
    val microphonePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startVoiceMessage()
        } else {
            callStatus = "إذن الميكروفون مطلوب لتسجيل الرسالة الصوتية."
        }
    }

    DisposableEffect(client) {
        onDispose {
            stopVoiceRecording.set(true)
            currentLiveCallJob?.cancel()
            liveCallController.release()
            client.close()
        }
    }
    var failure by remember { mutableStateOf(provisioningResult.exceptionOrNull()?.message) }

    AlertDialog(
        onDismissRequest = {
            stopVoiceRecording.set(true)
            liveCallJob?.cancel()
            onDismiss()
        },
        title = { Text("توصيل نفرتيتي") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    "هوية هذا الجهاز",
                    style = MaterialTheme.typography.titleSmall
                )
                provisioningInfo?.let { info ->
                    Text("Device ID", style = MaterialTheme.typography.labelMedium)
                    Text(info.deviceId, style = MaterialTheme.typography.bodySmall)
                    Text("Ed25519 Public Key (Base64)", style = MaterialTheme.typography.labelMedium)
                    Text(info.publicKeyBase64, style = MaterialTheme.typography.bodySmall)
                    Text("SHA-256 fingerprint", style = MaterialTheme.typography.labelMedium)
                    Text(info.fingerprintSha256, style = MaterialTheme.typography.bodySmall)
                    Button(
                        modifier = Modifier.padding(top = 10.dp),
                        onClick = {
                            val payload = "device_id=${info.deviceId}\npublic_key_base64=${info.publicKeyBase64}\nfingerprint_sha256=${info.fingerprintSha256}"
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("Nefertiti device registration", payload))
                            Toast.makeText(context, "تم نسخ بيانات التسجيل العامة.", Toast.LENGTH_SHORT).show()
                        }
                    ) {
                        Text("نسخ بيانات التسجيل للمشغّل")
                    }
                    Text(
                        "أرسل هذه البيانات العامة للمشغّل ليضيف الجهاز إلى جدول devices بدور push. لا تشارك أي مفتاح خاص؛ التطبيق لا يعرضه.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
                if (provisioningInfo == null) {
                    failure?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
                    }
                }

                Button(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp),
                    enabled = provisioningInfo != null &&
                        !callBusy &&
                        canChangeDefaultTextMode &&
                        (isDefaultTextMode || canEnableDefaultTextMode),
                    onClick = { onDefaultTextModeChange(!isDefaultTextMode) }
                ) {
                    Text(
                        if (isDefaultTextMode) {
                            "إيقاف استخدام نفرتيتي في المحادثة الرئيسية"
                        } else {
                            "تفعيل نفرتيتي في المحادثة الرئيسية"
                        }
                    )
                }
                Text(
                    if (isDefaultTextMode) {
                        "وضع نفرتيتي مفعّل: تُرسل الرسائل النصية من مربع المحادثة الرئيسي إلى بوابة نفرتيتي."
                    } else if (!canEnableDefaultTextMode) {
                        "لتفعيل هذا المسار، اختر منصة واحدة فقط في هذه المحادثة."
                    } else {
                        "يمكن جعل بوابة نفرتيتي مسار الإرسال النصي في المحادثة الرئيسية."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 6.dp)
                )
                Text(
                    "يتطلب هذا المسار اختيار منصة واحدة في المحادثة، ولا يدعم إرسال المرفقات بعد. الرسائل الصوتية تُرسل بعد إيقاف التسجيل.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 4.dp, bottom = 8.dp)
                )
                transcript.forEach { entry ->
                    Text(
                        if (entry.isUser) "أنت" else "نفرتيتي",
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(top = 10.dp)
                    )
                    Text(entry.text, style = MaterialTheme.typography.bodyMedium)
                }

                Button(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                    enabled = provisioningInfo != null && (!callBusy || recordingVoice),
                    onClick = {
                        if (recordingVoice) {
                            stopVoiceRecording.set(true)
                            recordingVoice = false
                            callStatus = "جارٍ إنهاء التسجيل وإرسال الرسالة الصوتية…"
                        } else if (!callBusy && (
                            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                                PackageManager.PERMISSION_GRANTED
                        )) {
                            startVoiceMessage()
                        } else if (!callBusy) {
                            microphonePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    }
                ) {
                    Text(
                        when {
                            recordingVoice -> "إيقاف التسجيل وإرسال"
                            callBusy -> "جارٍ إرسال الرسالة الصوتية…"
                            else -> "تسجيل رسالة صوتية"
                        }
                    )
                }
                callStatus?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                stopVoiceRecording.set(true)
                liveCallJob?.cancel()
                onDismiss()
            }) { Text("إغلاق") }
        }
    )
}

private data class NefertitiRelayTranscriptEntry(
    val isUser: Boolean,
    val text: String
)
