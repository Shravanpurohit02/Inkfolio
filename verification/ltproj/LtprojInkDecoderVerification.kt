import com.smartnotes.documentworkspace.importer.LtprojInkStrokeDecoder
import java.util.zip.ZipFile
fun main(args:Array<String>) {
 val zip=ZipFile(args[0]); val ids=java.io.File(args[1]).readLines().toSet(); var blobs=0; var strokes=0; var points=0; var errors=0
 val failures=mutableListOf<String>(); val colors=mutableSetOf<Int>()
 val e=zip.entries()
 while(e.hasMoreElements()) { val ent=e.nextElement(); if(ent.isDirectory || !ent.name.startsWith("Blobs/fobj")) continue
  if(ids.none { ent.name.lowercase().startsWith("blobs/fobjz$it") }) continue
  blobs++
  try { val data=zip.getInputStream(ent).use{it.readBytes()}; val result=LtprojInkStrokeDecoder.decodeBlob(data); strokes+=result.size; points+=result.sumOf{it.points.size}; result.mapNotNullTo(colors){it.color?.argb}; result.flatMap{it.points}.forEach { require(it.x.isFinite() && it.y.isFinite()) } }
  catch(ex:Exception) { errors++; failures.add(ent.name+" :: "+ex.message) }
 }
 val links=java.io.File(args[2]).readLines().filter{it.isNotBlank()}; var linkStrokes=0; var linkPoints=0
 links.forEach { val decoded=LtprojInkStrokeDecoder.decodeBase64InkStrokeList(it); linkStrokes+=decoded.size; linkPoints+=decoded.sumOf{stroke->stroke.points.size} }
 println("archive: referencedBlobs=$blobs strokes=$strokes points=$points colors=${colors.size} errors=$errors")
 println("links: records=${links.size} strokes=$linkStrokes points=$linkPoints")
 failures.forEach(::println)
 require(blobs==10 && strokes==518 && points==55685 && colors.size==3 && errors==0) { "Real archive regression test failed" }
 require(links.size==12 && linkStrokes > 0 && linkPoints > 0) { "InkLink decoding regression test failed" }
 try { LtprojInkStrokeDecoder.decodeBlob(byteArrayOf(0x0a, 0x05, 0x01)); error("truncated blob should fail") } catch (_: IllegalArgumentException) {}
 try { LtprojInkStrokeDecoder.decodeBlob(byteArrayOf()); error("empty blob should fail") } catch (_: IllegalArgumentException) {}
 println("PASS: archive counts, finite points, colours, InkLink decoding, malformed/truncated payload rejection")
}
