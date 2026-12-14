package ru.steamradar.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Steam Store public search. Uses the Kazakhstan store without requiring a Steam account. */
object SteamApi {
    suspend fun loadDeals(query: String = "", sort: DealSort = DealSort.DISCOUNT, minDiscount: Int = 0): List<SteamGame> =
        withContext(Dispatchers.IO) {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val url = URL(
                "https://store.steampowered.com/search/results/?query=$encoded" +
                    "&start=0&count=50&dynamic_data=&sort_by=_ASC&specials=1" +
                    "&infinite=1&cc=KZ&l=russian"
            )
            val connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15000
                readTimeout = 20000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
                setRequestProperty("Accept", "application/json, text/javascript, text/html, */*; q=0.01")
                setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.7")
                setRequestProperty("Referer", "https://store.steampowered.com/search/?specials=1&cc=KZ&l=russian")
            }
            try {
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (status !in 200..299) throw IllegalStateException("Steam вернул ошибку HTTP $status")
                if (body.isBlank()) throw IllegalStateException("Steam прислал пустой ответ")

                val html = try {
                    val json = JSONObject(body)
                    if (!json.optBoolean("success", true)) throw IllegalStateException("Steam отклонил запрос поиска")
                    json.optString("results_html").ifBlank { json.optString("html").ifBlank { body } }
                } catch (e: org.json.JSONException) {
                    body
                }

                val document = Jsoup.parse(html)
                val rows = document.select("a.search_result_row, a[data-ds-appid]")
                val parsed = rows.mapNotNull { row ->
                    val appId = row.attr("data-ds-appid").substringBefore(",").toLongOrNull()
                        ?: row.attr("data-appid").toLongOrNull() ?: return@mapNotNull null
                    val name = row.selectFirst(".title")?.text()?.trim().orEmpty()
                    if (name.isBlank()) return@mapNotNull null
                    val discount = row.selectFirst(".discount_pct")?.text()
                        ?.filter { it.isDigit() }?.toIntOrNull() ?: 0
                    val finalText = row.selectFirst(".discount_final_price")?.text()?.trim().orEmpty()
                    val originalText = row.selectFirst(".discount_original_price")?.text()?.trim().orEmpty()
                    if (finalText.isBlank()) return@mapNotNull null
                    val image = row.selectFirst(".search_capsule img")?.let { img ->
                        img.absUrl("src").ifBlank { img.absUrl("data-src") }
                    }.orEmpty()
                    SteamGame(
                        appId = appId, name = name, imageUrl = image, discountPercent = discount,
                        finalPrice = parsePrice(finalText), originalPrice = parsePrice(originalText),
                        finalPriceText = finalText, originalPriceText = originalText,
                        storeUrl = "https://store.steampowered.com/app/$appId/?cc=KZ&l=russian"
                    )
                }.distinctBy { it.appId }.filter { it.discountPercent >= minDiscount }

                if (parsed.isEmpty() && rows.isEmpty()) {
                    val pageText = document.text().lowercase()
                    if (pageText.contains("captcha") || pageText.contains("robot")) {
                        throw IllegalStateException("Steam временно ограничил автоматические запросы. попробуй позже.")
                    }
                }
                when (sort) {
                    DealSort.DISCOUNT -> parsed.sortedByDescending { it.discountPercent }
                    DealSort.PRICE_LOW -> parsed.sortedBy { it.finalPrice }
                    DealSort.PRICE_HIGH -> parsed.sortedByDescending { it.finalPrice }
                    DealSort.NAME -> parsed.sortedBy { it.name.lowercase() }
                    DealSort.RECENT -> parsed
                }
            } finally {
                connection.disconnect()
            }
        }

    private fun parsePrice(text: String): Long = text.filter { it.isDigit() }.toLongOrNull() ?: 0L
}

data class SteamGame(
    val appId: Long, val name: String, val imageUrl: String, val discountPercent: Int,
    val finalPrice: Long, val originalPrice: Long, val finalPriceText: String,
    val originalPriceText: String, val storeUrl: String
)

enum class DealSort(val title: String) {
    DISCOUNT("по скидке"), PRICE_LOW("сначала дешевле"), PRICE_HIGH("сначала дороже"),
    NAME("по названию"), RECENT("по новизне")
}
