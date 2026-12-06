package id.pembukuan

import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import java.io.OutputStream
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

val idLocale: Locale = Locale("id", "ID")

fun rp(n: Long): String =
    (if (n < 0) "-" else "") + "Rp" + NumberFormat.getInstance(idLocale).format(Math.abs(n))

fun dateOf(ts: Long): LocalDate = Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()).toLocalDate()

fun timeStr(ts: Long): String =
    DateTimeFormatter.ofPattern("EEE, dd MMM yyyy · HH:mm", idLocale)
        .format(Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()))

// Contoh: "Minggu, 06 Desember 2026" (hari + tanggal untuk nota/invoice)
fun fullDate(ts: Long): String =
    DateTimeFormatter.ofPattern("EEEE, dd MMMM yyyy", idLocale)
        .format(Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()))

fun clock(ts: Long): String = hm(ts)

private fun hm(ts: Long): String =
    DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()))

private fun esc(s: String) = "\"" + s.replace("\"", "\"\"") + "\""

fun buildCsv(list: List<Trx>): String {
    val sb = StringBuilder("Tanggal,Jam,Jenis,Keterangan,Total,Modal\n")
    for (t in list.sortedBy { it.ts }) {
        sb.append(dateOf(t.ts)).append(',')
            .append(hm(t.ts)).append(',')
            .append(if (t.isSale) "Penjualan" else "Pengeluaran").append(',')
            .append(esc(t.title)).append(',')
            .append(t.total).append(',')
            .append(t.cost).append('\n')
    }
    return sb.toString()
}

fun buildPdf(title: String, summary: List<String>, list: List<Trx>, out: OutputStream) {
    val doc = PdfDocument()
    val normal = Paint().apply { textSize = 10f }
    val bold = Paint().apply { textSize = 13f; isFakeBoldText = true }
    var n = 1
    var page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, n).create())
    var c = page.canvas
    var y = 50f

    c.drawText(title, 40f, y, bold); y += 24f
    for (s in summary) { c.drawText(s, 40f, y, normal); y += 15f }
    y += 12f
    c.drawText("Tanggal", 40f, y, bold); c.drawText("Keterangan", 120f, y, bold)
    c.drawText("Total", 450f, y, bold); y += 18f

    for (t in list.sortedBy { it.ts }) {
        if (y > 800f) {
            doc.finishPage(page); n++
            page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, n).create())
            c = page.canvas; y = 50f
        }
        c.drawText(dateOf(t.ts).toString(), 40f, y, normal)
        c.drawText(t.title.take(55), 120f, y, normal)
        c.drawText((if (t.isSale) "+" else "-") + rp(t.total), 450f, y, normal)
        y += 15f
    }
    doc.finishPage(page)
    doc.writeTo(out)
    doc.close()
}

data class Shop(
    val name: String,
    val address: String,
    val phone: String,
    val footer: String,
    val prefix: String
)

fun invoiceNo(prefix: String, id: Long): String = prefix + id.toString().padStart(4, '0')

fun receiptText(shop: Shop, t: Trx, items: List<Item>): String {
    val sb = StringBuilder()
    sb.append(shop.name).append('\n')
    if (shop.address.isNotBlank()) sb.append(shop.address).append('\n')
    if (shop.phone.isNotBlank()) sb.append("Telp/WA: ").append(shop.phone).append('\n')
    sb.append("--------------------------\n")
    if (t.isSale) sb.append("No: ").append(invoiceNo(shop.prefix, t.id)).append('\n')
    sb.append("Hari/Tgl: ").append(fullDate(t.ts)).append('\n')
    sb.append("Jam: ").append(clock(t.ts)).append('\n')
    sb.append(if (t.isSale) "Nota Penjualan" else "Pengeluaran").append("\n\n")
    if (t.isSale) {
        for (i in items) {
            sb.append(i.name).append('\n')
            sb.append("  ").append(i.qty).append(" x ").append(rp(i.price))
                .append(" = ").append(rp(i.qty * i.price)).append('\n')
        }
    } else {
        sb.append(t.title).append('\n')
        if (t.note.isNotBlank()) sb.append(t.note).append('\n')
    }
    sb.append("--------------------------\n")
    sb.append("Total: ").append(rp(t.total))
    if (shop.footer.isNotBlank()) sb.append("\n\n").append(shop.footer)
    return sb.toString()
}
