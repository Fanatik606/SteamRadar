package ru.steamradar.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.NumberFormat
import java.util.Locale

object SteamApi {
    suspend fun loadDeals(
        query: String = "",
        sort: DealSort = DealSort.DISCOUNT,
        minDiscount: Int = 0
    ): List<SteamGame> = withContext(Dispatchers.IO) {
        val items = if (query.isBlank()) {
            loadFeaturedSpecials()
        } else {
            loadSearchResults(query.trim())
        }

        val filtered = items.distinctBy { it.appId }
            .filter { it.discountPercent >= minDiscount }
        when (sort) {
            DealSort.DISCOUNT -> filtered.sortedByDescending { it.discountPercent }
            DealSort.PRICE_LOW -> filtered.sortedBy { it.finalPrice }
            DealSort.PRICE_HIGH -> filtered.sortedByDescending { it.finalPrice }
            DealSort.NAME -> filtered.sortedBy { it.name.lowercase(Locale.ROOT) }
            DealSort.RECENT -> filtered
        }
    }

    private fun loadFeaturedSpecials(): List<SteamGame> {
        val json = getJson("https://store.steampowered.com/api/featuredcategories/?cc=KZ&l=russian")
        val specials = json.optJSONObject("specials")
            ?: throw IllegalStateException("Steam не вернул раздел скидок (specials)")
        val items = specials.optJSONArray("items")
            ?: throw IllegalStateException("Steam вернул пустой раздел скидок")
        return parseFeaturedItems(items)
    }

    private fun parseFeaturedItems(items: JSONArray): List<SteamGame> {
        val result = ArrayList<SteamGame>()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val id = item.optLong("id", 0L)
            val name = item.optString("name").trim()
            if (id <= 0L || name.isBlank()) continue
            val discount = item.optInt("discount_percent", 0)
            if (discount <= 0) continue
            val final = item.optLong("final_price", 0L)
            val original = item.optLong("original_price", 0L)
            val currency = item.optString("currency", "KZT")
            val finalText = formatPrice(final, currency)
            val originalText = formatPrice(original, currency)
            result += SteamGame(
                appId = id,
                name = name,
                imageUrl = item.optString("header_image").ifBlank {
                    "https://cdn.akamai.steamstatic.com/steam/apps/$id/header.jpg"
                },
                discountPercent = discount,
                finalPrice = final,
                originalPrice = original,
                finalPriceText = finalText,
                originalPriceText = originalText,
                storeUrl = "https://store.steampowered.com/app/$id/?cc=KZ&l=russian"
            )
        }
        return result
    }

    private fun loadSearchResults(query: String): List<SteamGame> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val json = getJson("https://store.steampowered.com/api/storesearch/?term=$encoded&cc=KZ&l=russian")
        val items = json.optJSONArray("items")
            ?: throw IllegalStateException("Steam не вернул результаты поиска")
        val result = ArrayList<SteamGame>()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val id = item.optLong("id", 0L)
            val name = item.optString("name").trim()
            if (id <= 0L || name.isBlank()) continue
            val price = item.optJSONObject("price")
            val discount = price?.optInt("discount_percent", 0) ?: item.optInt("discount_percent", 0)
            val final = price?.optLong("final", 0L) ?: item.optLong("final_price", 0L)
            val original = price?.optLong("initial", 0L) ?: item.optLong("original_price", 0L)
            val finalText = price?.optString("final_formatted").orEmpty()
                .ifBlank { formatPrice(final, price?.optString("currency") ?: "KZT") }
            val originalText = price?.optString("initial_formatted").orEmpty()
                .ifBlank { formatPrice(original, price?.optString("currency") ?: "KZT") }
            result += SteamGame(
                appId = id,
                name = name,
                imageUrl = item.optString("tiny_image").ifBlank {
                    "https://cdn.akamai.steamstatic.com/steam/apps/$id/header.jpg"
                },
                discountPercent = discount,
                finalPrice = final,
                originalPrice = original,
                finalPriceText = finalText,
                originalPriceText = originalText,
                storeUrl = "https://store.steampowered.com/app/$id/?cc=KZ&l=russian"
            )
        }
        return result.filter { it.discountPercent > 0 }
    }

    private fun getJson(address: String): JSONObject {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 20000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
            setRequestProperty("Accept", "application/json, text/plain, */*")
            setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.7")
            setRequestProperty("Referer", "https://store.steampowered.com/")
        }
        try {
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) throw IllegalStateException("Steam вернул HTTP $status")
            if (body.isBlank()) throw IllegalStateException("Steam прислал пустой ответ")
            return try {
                JSONObject(body)
            } catch (e: Exception) {
                throw IllegalStateException("Steam вернул не JSON: " + body.take(120).replace("\n", " "))
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun formatPrice(value: Long, currency: String): String {
        if (value <= 0L) return "бесплатно"
        // Steam передаёт цены в KZT в тийынах: 100 единиц = 1 тенге.
        val normalizedValue = if (currency.equals("KZT", ignoreCase = true)) value / 100L else value
        val amount = NumberFormat.getIntegerInstance(Locale("ru", "KZ")).format(normalizedValue)
        return when (currency.uppercase(Locale.ROOT)) {
            "KZT" -> "$amount ₸"
            "RUB" -> "$amount ₽"
            "USD" -> "$" + amount
            "EUR" -> amount + " €"
            else -> "$amount $currency"
        }
    }
}

data class SteamGame(
    val appId: Long,
    val name: String,
    val imageUrl: String,
    val discountPercent: Int,
    val finalPrice: Long,
    val originalPrice: Long,
    val finalPriceText: String,
    val originalPriceText: String,
    val storeUrl: String
)

enum class DealSort(val title: String) {
    DISCOUNT("по скидке"),
    PRICE_LOW("сначала дешевле"),
    PRICE_HIGH("сначала дороже"),
    NAME("по названию"),
    RECENT("по новизне")
}
