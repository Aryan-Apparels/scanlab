package qr.lab

internal val decoderModes = baseDecoderModes + listOf(
    DecoderMode(R.string.lab_qreader) { QReaderDecoder(it) },
    DecoderMode(R.string.lab_adnet, single = true) { AdNetDecoder(it) },
    DecoderMode(R.string.lab_dynamsoft) { DynamsoftDecoder(it, "default") },
    DecoderMode(R.string.lab_dynamsoft_rate) { DynamsoftDecoder(it, "read_rate") },
    DecoderMode(R.string.lab_dynamsoft_dense) { DynamsoftDecoder(it, "dense") },
)
