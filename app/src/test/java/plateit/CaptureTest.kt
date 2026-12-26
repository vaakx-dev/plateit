package plateit

import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class CaptureTest {
    @Test fun strictSeedDoesNotTreatNumericFoodNamesAsBarcodes() {
        for (text in listOf("", "100", "12345", "123456789012345", "12 3456", "1234a6", "１２３４５６")) {
            assertNull(text, barcodeSeed(text))
        }
        assertEquals("000123", barcodeSeed("000123"))
        assertEquals("01234567890123", barcodeSeed("01234567890123"))
        assertEquals("01234567", normalizeBarcode(" 01 234 567\n"))
        assertNull(normalizeBarcode("00123456?"))
        assertNull(normalizeBarcode("-123456"))
    }

    @Test fun scannerDecodesPaddedLuminanceRowsAcrossAllSupportedFormats() {
        val reader = BarcodeReader()
        val codes = mapOf(BarcodeFormat.EAN_13 to "4006381333931", BarcodeFormat.EAN_8 to "96385074",
            BarcodeFormat.UPC_A to "036000291452", BarcodeFormat.UPC_E to "04252614", BarcodeFormat.CODE_128 to "LOT-A001")
        for ((format, code) in codes) {
            val image = MultiFormatWriter().encode(code, format, 640, 120)
            val stride = 672
            val y = ByteBuffer.allocateDirect(stride * image.height - 32)
            for (row in 0 until image.height) for (x in 0 until image.width) {
                y.put(row * stride + x, if (image[x, row]) 0 else -1)
            }
            assertEquals(format.name, code, reader.read(y, image.width, image.height, stride))
        }
        assertNull(reader.read(ByteBuffer.allocate(640 * 120), 640, 120, 640))
    }

    @Test fun scanMatchesLocalEditsAndPaddedUpcWithoutMatchingPartialCodes() {
        val catalogue = Food(name = "Milk", barcode = "036000291452")
        val edit = Food(name = "Oat milk", barcode = "0036000291452")
        val library = FoodLibrary(Diary(foods = listOf(edit)), listOf(catalogue))
        assertEquals(edit, library.byBarcode("036000291452"))
        assertEquals(edit, library.search("0 36000 29145 2").first())
        assertEquals(catalogue, FoodLibrary(Diary(), listOf(catalogue)).byBarcode("0036000291452"))
        assertNull(library.byBarcode("36000291452"))
        assertNull(FoodLibrary(Diary(foods = listOf(edit.copy(archived = true))), emptyList()).byBarcode(edit.barcode))
    }

    @Test fun packServingScalesPerHundredNutrientsAndConvertsMinerals() {
        val body = """{"status":1,"product":{"product_name":"Oats","brands":"Farm","serving_size":"1 bowl (50 g)",
            "nutriments":{"energy-kcal_100g":380,"energy_100g":1600,"proteins_100g":"12","saturated-fat_100g":1,
            "carbohydrates_100g":60,"fiber_100g":6,"sugars_100g":0,"sodium_100g":0.25,"vitamin-d_100g":0.00001,"fat_serving":8}}}"""
        val food = parseOpenFoodFacts(body, "00012345")!!
        assertEquals("Farm · Oats", food.name)
        assertEquals("00012345", food.barcode)
        assertEquals("1 bowl (50 g)", food.serving)
        assertEquals(50.0, food.grams)
        assertNull(food.ml)
        assertEquals(mapOf("kcal" to 190.0, "protein" to 6.0, "saturated" to 0.5, "carbs" to 30.0,
            "sugar" to 0.0, "fibre" to 3.0, "sodium" to 125.0, "vitamin D" to 5.0), food.nutrients)
    }

    @Test fun volumeAndKilojoulesDoNotInventMassOrMissingNutrients() {
        val body = """{"status":1,"product":{"product_name":"Juice","serving_quantity":"250","serving_quantity_unit":"ml",
            "nutriments":{"energy_100g":418.4,"fat_100g":null,"proteins_100g":-1,"sugars_100g":"NaN"}}}"""
        val food = parseOpenFoodFacts(body, "12345678")!!
        assertEquals("250 mL", food.serving)
        assertEquals(250.0, food.ml)
        assertNull(food.grams)
        assertEquals(250.0, food.nutrients.getValue("kcal"), 0.0001)
        assertEquals(1, food.nutrients.size)
        val partial = parseOpenFoodFacts("""{"status":1,"product":{"product_name":"Oats"}}""", "12345678")!!
        assertEquals(100.0, partial.grams)
        assertTrue(partial.nutrients.isEmpty())
    }

    @Test fun invalidAndMissingProductsCannotOpenAnEditorAsAMatch() {
        for (body in listOf("", "not json", "null", "[]", "{}", "{\"status\":1}",
            """{"status":0,"product":{"product_name":"Oats"}}""", """{"status":1,"product":[]} """,
            """{"status":1,"code":"00999999","product":{"product_name":"Oats"}}""",
            """{"status":1,"product":{"nutriments":null}}""")) assertNull(body, parseOpenFoodFacts(body, "12345678"))
    }

    @Test fun decimalCommaAndPointAreEquivalentForServingsAndWeight() {
        val food = Food(grams = 25.0, nutrients = mapOf("kcal" to 75.0))
        assertEquals(Portion(food, 1.5), Quantity("1,5").portion(food))
        assertEquals(Quantity("1.5").portion(food), Quantity("37,5", "g").portion(food))
        assertNull(Quantity("1,2.3").portion(food))
        assertNull(Quantity("-0,5").portion(food))
    }
}
