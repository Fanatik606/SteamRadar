package ru.steamradar.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import java.net.URLEncoder

/** Loads discounted games from the public Steam Store search endpoint. */
object SteamApi {
    suspend fun loadDeals(query: String = "", sort: DealSort = DealSort.DISCOUNT, minDiscount: Int = 0): List<SteamGame> = withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val sortParam = when (sort) {
            DealSort.DISCOUNT -> "Discount_DESC"
            DealSort.PRICE_LOW -> "Price_ASC"
            DealSort.PRICE_HIGH -> "Price_DESC"
            DealSort.NAME -> "Name_ASC"
            DealSort.RECENT -> "Released_DESC"
        }
        // Steam expects the search term in "term", not "query".
        val url = "https://store.steampowered.com/search/results/?term=$encoded&start=0&count=50&sort_by=$sortParam&specials=1&ndl=1&cc=KZ&l=russian&json=1"
        val connection = java.net.URL(url).openConnection()
        connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36 SteamRadar/0.2")
        connection.setRequestProperty("Accept", "application/json, text/javascript, */*; q=0.01")
        connection.setRequestProperty("Referer", "https://store.steampowered.com/search/?specials=1&cc=KZ&l=russian")
        connection.connectTimeout = 15000
        connection.readTimeout = 20000
        val status = (connection as? java.net.HttpURLConnection)?.responseCode ?: 200
        val stream = if (status in 200..299) connection.getInputStream() else (connection as? java.net.HttpURLConnection)?.errorStream
            ?: throw IllegalStateException("Steam HTTP $status")
        val body = stream.bufferedReader().use { it.readText() }
        val json = org.json.JSONObject(body)
        if (!json.optBoolean("success", true)) throw IllegalStateException("Steam search failed")
        val html = json.optString("results_html", "")
        val doc = Jsoup.parse(html)
        doc.select("a.search_result_row, a[data-ds-appid]").mapNotNull { row ->
            val appId = row.attr("data-ds-appid").substringBefore(",").toLongOrNull() ?: return@mapNotNull null
            val name = row.selectFirst(".title")?.text()?.trim().orEmpty()
            if (name.isBlank()) return@mapNotNull null
            val discount = row.selectFirst(".discount_pct")?.text()?.replace("%", "")?.replace("-", "")?.trim()?.toIntOrNull() ?: 0
            val finalText = row.selectFirst(".discount_final_price")?.text()?.trim().orEmpty()
            val originalText = row.selectFirst(".discount_original_price")?.text()?.trim().orEmpty()
            val finalPrice = finalText.filter { it.isDigit() }.toLongOrNull() ?: 0L
            val originalPrice = originalText.filter { it.isDigit() }.toLongOrNull() ?: finalPrice
            SteamGame(
                appId = appId,
                name = name,
                imageUrl = row.selectFirst(".search_capsule img")?.attr("src").orEmpty(),
                discountPercent = discount,
                finalPrice = finalPrice,
                originalPrice = originalPrice,
                finalPriceText = finalText,
                originalPriceText = originalText,
                storeUrl = "https://store.steampowered.com/app/$appId/"
            )
        }.filter { it.discountPercent >= minDiscount && it.finalPriceText.isNotBlank() }
    }
}
