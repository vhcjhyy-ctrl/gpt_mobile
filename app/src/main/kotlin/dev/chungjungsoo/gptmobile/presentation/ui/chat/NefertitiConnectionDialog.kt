package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.nefertiti.NefertitiProvisioningInfo
import dev.chungjungsoo.gptmobile.data.nefertiti.NefertitiRelayClient
import kotlinx.coroutines.launch

@Composable
fun NefertitiConnectionDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val client = remember(context) { NefertitiRelayClient(context) }
    DisposableEffect(client) {
        onDispose { client.close() }
    }

    val provisioningResult = remember(client) {
        runCatching { client.provisioningInfo() }
    }
    val provisioningInfo: NefertitiProvisioningInfo? = provisioningResult.getOrNull()
    var draft by rememberSaveable { mutableStateOf("مرحبًا نفرتيتي، اختبري اتصال التطبيق.") }
    var busy by remember { mutableStateOf(false) }
    var requestStatus by remember { mutableStateOf<String?>(null) }
    var reply by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf(provisioningResult.exceptionOrNull()?.message) }
    val scope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = onDismiss,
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
                failure?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
                }

                Text(
                    "اختبار الشات النصي",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 18.dp, bottom = 6.dp)
                )
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 4,
                    label = { Text("رسالة الاختبار") },
                    enabled = !busy
                )
                Button(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                    enabled = !busy && provisioningInfo != null && draft.isNotBlank(),
                    onClick = {
                        busy = true
                        reply = null
                        failure = null
                        requestStatus = "جارٍ إرسال الرسالة إلى بوابة نفرتيتي…"
                        scope.launch {
                            try {
                                val result = client.sendText(
                                    chatId = "nefertiti-android-test",
                                    text = draft,
                                    onQueued = { requestId ->
                                        requestStatus = "تم قبول الطلب: $requestId. أنتظر رد المحرك…"
                                    }
                                )
                                reply = result.reply
                                requestStatus = "اكتمل الاتصال بنجاح."
                            } catch (error: Exception) {
                                failure = error.message ?: "تعذر إكمال الاتصال."
                                requestStatus = "فشل اختبار الاتصال."
                            } finally {
                                busy = false
                            }
                        }
                    }
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.padding(end = 8.dp),
                            strokeWidth = 2.dp
                        )
                    }
                    Text(if (busy) "جارٍ الاتصال…" else "إرسال اختبار")
                }
                requestStatus?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                }
                reply?.let {
                    Text("رد نفرتيتي", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 10.dp))
                    Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                }
                failure?.takeIf { provisioningInfo != null }?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("إغلاق") }
        }
    )
}
