package local.bookdoctorc

import android.util.Xml
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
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
        fun decode(meta:JSONObject):List<DanmakuLine> {
            require(meta.getString("format")=="bilibili-xml" && meta.getString("encoding")=="gzip+base64")
            val length=meta.getInt("length")
            require(length in 1..16777216)
            val bytes=Base64.getDecoder().decode(meta.getString("data"))
            val text=GZIPInputStream(bytes.inputStream()).use { input ->
                val out=ByteArrayOutputStream(minOf(length,65536))
                val buf=ByteArray(16384)
                while(true){
                    val n=input.read(buf)
                    if(n<0)break
                    require(out.size()+n<=length)
                    out.write(buf,0,n)
                }
                require(out.size()==length)
                out.toString("UTF-8").removePrefix("\uFEFF")
            }
            require("<!DOCTYPE" !in text && "<!ENTITY" !in text)
            val parser=Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false)
            parser.setInput(text.reader())
            val lines=ArrayList<DanmakuLine>()
            var cid:String?=null
            var count=0
            while(parser.next()!=XmlPullParser.END_DOCUMENT){
                if(parser.eventType!=XmlPullParser.START_TAG)continue
                when(parser.name){
                    "chatid"->cid=parser.nextText().trim()
                    "d"->{
                        require(++count<=100000)
                        val p=parser.getAttributeValue(null,"p").orEmpty()
                        parse(p,parser.nextText())?.let{lines.add(it)}
                    }
                }
            }
            require(cid==meta.getString("cid") && count==meta.getInt("count"))
            return lines.sortedBy{it.at}
        }
    }
}
