// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.graphics.Bitmap
import android.util.Size
import com.googlecode.tesseract.android.TessBaseAPI
import com.radzivon.bartoshyk.avif.coder.HeifCoder
import com.radzivon.bartoshyk.avif.coder.PreferredColorConfig

interface OcrFactory { fun create(): OcrSession }
interface OcrSession {
    fun start(path: String, languages: String, bitmap: Bitmap)
    fun recognize()
    fun text(): String?
    fun stop()
    fun recycle()
}

class OcrBridge : OcrFactory, OcrSession {
    private var api: TessBaseAPI? = null
    override fun create(): OcrSession = OcrBridge().apply { api = TessBaseAPI() }
    override fun start(path: String, languages: String, bitmap: Bitmap) {
        val engine = checkNotNull(api)
        check(engine.init(path, languages, TessBaseAPI.OEM_LSTM_ONLY))
        engine.pageSegMode = TessBaseAPI.PageSegMode.PSM_AUTO
        engine.setImage(bitmap)
    }
    override fun recognize() { api!!.getHOCRText(0) }
    override fun text(): String? = api!!.utF8Text
    override fun stop() = api!!.stop()
    override fun recycle() = api!!.recycle()
}

interface HeifDecoder {
    fun size(data: ByteArray): Size
    fun decode(data: ByteArray): Bitmap
}

class HeifBridge : HeifDecoder {
    override fun size(data: ByteArray) = requireNotNull(HeifCoder().getSize(data))
    override fun decode(data: ByteArray) = HeifCoder().decode(data, PreferredColorConfig.RGBA_8888)
}
