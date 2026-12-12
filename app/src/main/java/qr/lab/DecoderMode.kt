package qr.lab

import android.content.Context

internal class DecoderMode(
    val label: Int,
    val single: Boolean = false,
    val create: (Context) -> LabDecoder,
)

internal val baseDecoderModes = listOf(
    DecoderMode(R.string.lab_mlkit) { MlKitDecoder() },
    DecoderMode(R.string.lab_zxing) { ZxingDecoder() },
    DecoderMode(R.string.lab_zbar) { ZbarDecoder() },
    DecoderMode(R.string.lab_wechat) { WeChatDecoder(it, true) },
    DecoderMode(R.string.lab_wechat_plain) { WeChatDecoder(it, false) },
)
