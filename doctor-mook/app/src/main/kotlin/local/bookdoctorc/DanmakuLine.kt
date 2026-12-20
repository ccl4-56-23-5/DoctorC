package local.bookdoctorc

import android.util.Xml
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.util.Base64
import java.util.zip.GZIPInputStream

internal data class DanmakuLine(val at:Long,val mode:Int,val color:Int,val weight:Int,val text:String) {
    companion object {
        fun parse(p:String,body:String):DanmakuLine? {
            val fields=p.split(',',limit=10)
            val seconds=fields.firstOrNull()?.toDoubleOrNull() ?: return null
            val mode=fields.getOrNull(1)?.toIntOrNull() ?: return null
            if(!seconds.isFinite() || seconds !in 0.0..604800.0 || mode !in 1..6)return null
            val text=body.trim().replace('\n',' ').replace('\r',' ').take(240)
            if(text.isEmpty())return null
            val rgb=fields.getOrNull(3)?.toIntOrNull() ?: 0xffffff
            val weight=fields.getOrNull(8)?.toIntOrNull()?.coerceIn(0,10) ?: 0
            return DanmakuLine((seconds*1000).toLong(),mode,rgb or 0xff000000.toInt(),weight,text)
        }
        fun decode(
            meta: JSONObject,
            xml: java.io.InputStream? = null,
            parser: XmlPullParser = Xml.newPullParser(),
            cancelled: () -> Boolean = { false },
            onSample: () -> Unit = {}
        ): List<DanmakuLine> {
            require(meta.getString("format") == "bilibili-xml")
            val length = meta.getLong("length")
            require(length > 0)
            val source = if (xml != null) {
                require(meta.getString("encoding") == "xml-entry")
                xml
            } else {
                require(meta.getString("encoding") == "gzip+base64" && length <= 16777216L)
                val data = Base64.getDecoder().decode(meta.getString("data"))
                GZIPInputStream(data.inputStream())
            }
            return source.use { raw ->
                val input = object : java.io.InputStream() {
                    var seen = 0L
                    override fun read(): Int {
                        val n = raw.read()
                        if (n >= 0) require(++seen <= length)
                        return n
                    }
                    override fun read(buf: ByteArray, off: Int, len: Int): Int {
                        if (cancelled()) throw java.util.concurrent.CancellationException()
                        val n = raw.read(buf, off, len)
                        if (n > 0) { seen += n; require(seen <= length) }
                        return n
                    }
                }
                if (parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL))
                    parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
                parser.setInput(input, "UTF-8")
                val lines = ArrayList<DanmakuLine>()
                // Bound only the display cache. Every original record is parsed and counted.
                val budget = Runtime.getRuntime().maxMemory() / 6
                var used = 0L
                var stride = 1L
                var eligible = 0L
                var cid: String? = null
                var count = 0L
                while (parser.nextToken() != XmlPullParser.END_DOCUMENT) {
                    require(parser.eventType != XmlPullParser.DOCDECL)
                    if (parser.eventType != XmlPullParser.START_TAG) continue
                    if (parser.depth == 1) require(parser.name == "i")
                    if (parser.depth != 2) continue
                    when (parser.name) {
                        "chatid" -> { require(cid == null); cid = parser.nextText().trim() }
                        "d" -> {
                            count++
                            val p = parser.getAttributeValue(null, "p").orEmpty()
                            val line = parse(p, parser.nextText()) ?: continue
                            if (eligible++ % stride != 0L) continue
                            lines.add(line)
                            used += 128 + 2 * line.text.length
                            if (used > budget) {
                                onSample()
                                stride *= 2
                                used = 0
                                var next = 0
                                for (i in lines.indices step 2) {
                                    val kept = lines[i]
                                    lines[next++] = kept
                                    used += 128 + 2 * kept.text.length
                                }
                                lines.subList(next, lines.size).clear()
                            }
                        }
                    }
                }
                require(input.seen == length && cid == meta.getString("cid") && count == meta.getLong("count"))
                lines.sortBy { it.at }
                lines
            }
        }
    }
}
