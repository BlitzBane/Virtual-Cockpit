package com.adityaapte.virtualcockpit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AColor
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import com.adityaapte.virtualcockpit.navmath.BoardingPass
import com.adityaapte.virtualcockpit.navmath.BoardingPassParser
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Reads the barcode on a boarding pass (photo, screenshot or airline PDF) on the phone with the
 * bundled ML Kit model, then turns each leg into a saved [FlightPlan]. Nothing is uploaded, and
 * the image and the passenger name are not kept.
 */
object BoardingPassImport {
    sealed class Result {
        data class Ok(val plans: List<FlightPlan>, val notes: List<String>) : Result()
        data class Error(val message: String) : Result()
    }

    private val scanner by lazy {
        BarcodeScanning.getClient(
            BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_PDF417, Barcode.FORMAT_AZTEC, Barcode.FORMAT_QR_CODE, Barcode.FORMAT_DATA_MATRIX)
                .build()
        )
    }

    suspend fun fromUri(ctx: Context, uri: Uri): Result = withContext(Dispatchers.IO) {
        val mime = ctx.contentResolver.getType(uri) ?: ""
        val images: List<InputImage> = runCatching {
            if (mime == "application/pdf" || uri.toString().endsWith(".pdf", true)) pdfPages(ctx, uri).map { InputImage.fromBitmap(it, 0) }
            else listOf(InputImage.fromFilePath(ctx, uri))
        }.getOrElse { return@withContext Result.Error("Could not open the file: ${it.message}") }
        if (images.isEmpty()) return@withContext Result.Error("The file has no pages.")

        val texts = images.flatMap { scan(it) }
        if (texts.isEmpty()) return@withContext Result.Error(
            "Couldn't read the pass: no barcode found. Use a sharp, well-lit photo or screenshot with the whole barcode in view, or the airline's PDF."
        )
        val bp: BoardingPass = texts.firstNotNullOfOrNull { BoardingPassParser.parse(it) }
            ?: return@withContext Result.Error("A barcode was found, but it is not an IATA boarding pass barcode.")
        toPlans(ctx, bp)
    }

    private suspend fun scan(img: InputImage): List<String> = suspendCancellableCoroutine { cont ->
        scanner.process(img)
            .addOnSuccessListener { list -> if (cont.isActive) cont.resume(list.mapNotNull { it.rawValue }) }
            .addOnFailureListener { if (cont.isActive) cont.resume(emptyList()) }
    }

    /** First pages of an airline PDF, rendered large enough for a dense PDF417 code. */
    private fun pdfPages(ctx: Context, uri: Uri, maxPages: Int = 3): List<Bitmap> {
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: return emptyList()
        return pfd.use {
            PdfRenderer(it).use { r ->
                (0 until minOf(r.pageCount, maxPages)).map { i ->
                    r.openPage(i).use { page ->
                        val scale = 2400f / maxOf(page.width, page.height)
                        val bmp = Bitmap.createBitmap((page.width * scale).toInt(), (page.height * scale).toInt(), Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(AColor.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }
            }
        }
    }

    private suspend fun toPlans(ctx: Context, bp: BoardingPass): Result {
        val repo = AirportRepository.get(ctx)
        val notes = ArrayList<String>()
        val plans = bp.legs.mapNotNull { leg ->
            val from = repo.findByIata(leg.fromIata)
            val to = repo.findByIata(leg.toIata)
            if (from == null || to == null) {
                notes += "${leg.flight}: airport ${if (from == null) leg.fromIata else leg.toIata} is not in the airport list."
                return@mapNotNull null
            }
            if (leg.date == null) notes += "${leg.flight}: no date on the pass."
            FlightPlanStore.add(
                ctx, FlightPlan(
                    id = FlightPlanStore.newId(), from = from, to = to,
                    flight = leg.flight, date = leg.date?.toString(), seat = leg.seat
                )
            )
        }
        return if (plans.isEmpty()) Result.Error(notes.joinToString(" ").ifBlank { "No flights found on the pass." })
        else Result.Ok(plans, notes)
    }
}

/** Plain-language window side for a seat letter. Aircraft type is unknown, so only A, F and K are said. */
fun seatSideHint(seat: String?): String? {
    val l = seat?.lastOrNull()?.uppercaseChar() ?: return null
    return when (l) {
        'A' -> "window, left side"
        'F' -> "window on the right in a 3-3 cabin"
        'K' -> "window, right side (wide-body)"
        'C', 'D' -> "aisle in a 3-3 cabin"
        else -> null
    }
}
