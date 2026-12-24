package com.minetallest.openmi.data

import java.text.NumberFormat
import java.util.Currency
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class CountryCurrency(
    val code: String,
    val name: String,
    val currency: String,
) {
    val flag: String get() = CurrencyManager.countryFlag(code)
}

data class ConvertedMoney(
    val amount: Double,
    val currency: String,
    val fallbackToUsd: Boolean = false,
)

data class FormattedMoney(
    val text: String,
    val amount: Double,
    val currency: String,
    val isMyr: Boolean,
)

/**
 * Shared country detection, multi-currency conversion (base MYR), zero-decimal handling,
 * and formatting — matching openmi-website/currency.js.
 */
object CurrencyManager {

    const val FX_API_URL = "https://open.er-api.com/v6/latest/MYR"
    const val FX_TTL_MS = 6L * 60L * 60L * 1000L

    val ZERO_DECIMAL_CURRENCIES: Set<String> = setOf(
        "IDR", "JPY", "KRW", "VND", "CLP", "PYG", "UGX", "RWF",
        "ISK", "HUF", "TWD", "KHR", "LAK", "MMK", "GNF", "BIF", "DJF", "KMF", "VUV",
    )

    val FALLBACK_RATES_MYR: Map<String, Double> = mapOf(
        "MYR" to 1.0,
        "USD" to 0.225,
        "EUR" to 0.208,
        "GBP" to 0.177,
        "SGD" to 0.302,
        "IDR" to 3560.0,
        "PHP" to 13.1,
        "THB" to 7.75,
        "VND" to 5720.0,
        "BND" to 0.302,
        "AUD" to 0.345,
        "NZD" to 0.378,
        "CAD" to 0.315,
        "INR" to 19.0,
        "JPY" to 34.5,
        "KRW" to 314.0,
        "CNY" to 1.63,
        "HKD" to 1.75,
        "TWD" to 7.3,
        "BRL" to 1.3,
        "MXN" to 4.55,
        "AED" to 0.826,
        "SAR" to 0.844,
        "CHF" to 0.198,
        "SEK" to 2.42,
        "NOK" to 2.48,
        "DKK" to 1.55,
        "PLN" to 0.91,
        "TRY" to 7.75,
        "ZAR" to 4.08,
        "NGN" to 370.0,
        "PKR" to 62.5,
        "BDT" to 26.8,
        "LKR" to 66.0,
        "NPR" to 30.4,
        "KES" to 29.0,
        "EGP" to 11.1,
        "ARS" to 225.0,
        "CLP" to 218.0,
        "COP" to 990.0,
        "PEN" to 0.85,
        "RUB" to 22.0,
        "UAH" to 9.3,
        "ILS" to 0.84,
        "QAR" to 0.82,
        "KWD" to 0.069,
        "BHD" to 0.085,
        "OMR" to 0.087,
        "CZK" to 5.25,
        "HUF" to 84.0,
        "RON" to 1.03,
        "MMK" to 472.0,
        "KHR" to 915.0,
        "LAK" to 4950.0,
    )

    val COUNTRIES: List<CountryCurrency> = listOf(
        CountryCurrency("AF", "Afghanistan", "AFN"),
        CountryCurrency("AL", "Albania", "ALL"),
        CountryCurrency("DZ", "Algeria", "DZD"),
        CountryCurrency("AD", "Andorra", "EUR"),
        CountryCurrency("AO", "Angola", "AOA"),
        CountryCurrency("AG", "Antigua and Barbuda", "XCD"),
        CountryCurrency("AR", "Argentina", "ARS"),
        CountryCurrency("AM", "Armenia", "AMD"),
        CountryCurrency("AU", "Australia", "AUD"),
        CountryCurrency("AT", "Austria", "EUR"),
        CountryCurrency("AZ", "Azerbaijan", "AZN"),
        CountryCurrency("BS", "Bahamas", "BSD"),
        CountryCurrency("BH", "Bahrain", "BHD"),
        CountryCurrency("BD", "Bangladesh", "BDT"),
        CountryCurrency("BB", "Barbados", "BBD"),
        CountryCurrency("BY", "Belarus", "BYN"),
        CountryCurrency("BE", "Belgium", "EUR"),
        CountryCurrency("BZ", "Belize", "BZD"),
        CountryCurrency("BJ", "Benin", "XOF"),
        CountryCurrency("BT", "Bhutan", "BTN"),
        CountryCurrency("BO", "Bolivia", "BOB"),
        CountryCurrency("BA", "Bosnia and Herzegovina", "BAM"),
        CountryCurrency("BW", "Botswana", "BWP"),
        CountryCurrency("BR", "Brazil", "BRL"),
        CountryCurrency("BN", "Brunei", "BND"),
        CountryCurrency("BG", "Bulgaria", "BGN"),
        CountryCurrency("BF", "Burkina Faso", "XOF"),
        CountryCurrency("BI", "Burundi", "BIF"),
        CountryCurrency("CV", "Cabo Verde", "CVE"),
        CountryCurrency("KH", "Cambodia", "KHR"),
        CountryCurrency("CM", "Cameroon", "XAF"),
        CountryCurrency("CA", "Canada", "CAD"),
        CountryCurrency("CF", "Central African Republic", "XAF"),
        CountryCurrency("TD", "Chad", "XAF"),
        CountryCurrency("CL", "Chile", "CLP"),
        CountryCurrency("CN", "China", "CNY"),
        CountryCurrency("CO", "Colombia", "COP"),
        CountryCurrency("KM", "Comoros", "KMF"),
        CountryCurrency("CG", "Congo", "XAF"),
        CountryCurrency("CD", "Congo (DRC)", "CDF"),
        CountryCurrency("CR", "Costa Rica", "CRC"),
        CountryCurrency("CI", "Côte d'Ivoire", "XOF"),
        CountryCurrency("HR", "Croatia", "EUR"),
        CountryCurrency("CU", "Cuba", "CUP"),
        CountryCurrency("CY", "Cyprus", "EUR"),
        CountryCurrency("CZ", "Czechia", "CZK"),
        CountryCurrency("DK", "Denmark", "DKK"),
        CountryCurrency("DJ", "Djibouti", "DJF"),
        CountryCurrency("DM", "Dominica", "XCD"),
        CountryCurrency("DO", "Dominican Republic", "DOP"),
        CountryCurrency("EC", "Ecuador", "USD"),
        CountryCurrency("EG", "Egypt", "EGP"),
        CountryCurrency("SV", "El Salvador", "USD"),
        CountryCurrency("GQ", "Equatorial Guinea", "XAF"),
        CountryCurrency("ER", "Eritrea", "ERN"),
        CountryCurrency("EE", "Estonia", "EUR"),
        CountryCurrency("SZ", "Eswatini", "SZL"),
        CountryCurrency("ET", "Ethiopia", "ETB"),
        CountryCurrency("FJ", "Fiji", "FJD"),
        CountryCurrency("FI", "Finland", "EUR"),
        CountryCurrency("FR", "France", "EUR"),
        CountryCurrency("GA", "Gabon", "XAF"),
        CountryCurrency("GM", "Gambia", "GMD"),
        CountryCurrency("GE", "Georgia", "GEL"),
        CountryCurrency("DE", "Germany", "EUR"),
        CountryCurrency("GH", "Ghana", "GHS"),
        CountryCurrency("GR", "Greece", "EUR"),
        CountryCurrency("GD", "Grenada", "XCD"),
        CountryCurrency("GT", "Guatemala", "GTQ"),
        CountryCurrency("GN", "Guinea", "GNF"),
        CountryCurrency("GW", "Guinea-Bissau", "XOF"),
        CountryCurrency("GY", "Guyana", "GYD"),
        CountryCurrency("HT", "Haiti", "HTG"),
        CountryCurrency("HN", "Honduras", "HNL"),
        CountryCurrency("HK", "Hong Kong", "HKD"),
        CountryCurrency("HU", "Hungary", "HUF"),
        CountryCurrency("IS", "Iceland", "ISK"),
        CountryCurrency("IN", "India", "INR"),
        CountryCurrency("ID", "Indonesia", "IDR"),
        CountryCurrency("IR", "Iran", "IRR"),
        CountryCurrency("IQ", "Iraq", "IQD"),
        CountryCurrency("IE", "Ireland", "EUR"),
        CountryCurrency("IL", "Israel", "ILS"),
        CountryCurrency("IT", "Italy", "EUR"),
        CountryCurrency("JM", "Jamaica", "JMD"),
        CountryCurrency("JP", "Japan", "JPY"),
        CountryCurrency("JO", "Jordan", "JOD"),
        CountryCurrency("KZ", "Kazakhstan", "KZT"),
        CountryCurrency("KE", "Kenya", "KES"),
        CountryCurrency("KI", "Kiribati", "AUD"),
        CountryCurrency("KP", "North Korea", "KPW"),
        CountryCurrency("KR", "South Korea", "KRW"),
        CountryCurrency("KW", "Kuwait", "KWD"),
        CountryCurrency("KG", "Kyrgyzstan", "KGS"),
        CountryCurrency("LA", "Laos", "LAK"),
        CountryCurrency("LV", "Latvia", "EUR"),
        CountryCurrency("LB", "Lebanon", "LBP"),
        CountryCurrency("LS", "Lesotho", "LSL"),
        CountryCurrency("LR", "Liberia", "LRD"),
        CountryCurrency("LY", "Libya", "LYD"),
        CountryCurrency("LI", "Liechtenstein", "CHF"),
        CountryCurrency("LT", "Lithuania", "EUR"),
        CountryCurrency("LU", "Luxembourg", "EUR"),
        CountryCurrency("MO", "Macao", "MOP"),
        CountryCurrency("MG", "Madagascar", "MGA"),
        CountryCurrency("MW", "Malawi", "MWK"),
        CountryCurrency("MY", "Malaysia", "MYR"),
        CountryCurrency("MV", "Maldives", "MVR"),
        CountryCurrency("ML", "Mali", "XOF"),
        CountryCurrency("MT", "Malta", "EUR"),
        CountryCurrency("MH", "Marshall Islands", "USD"),
        CountryCurrency("MR", "Mauritania", "MRU"),
        CountryCurrency("MU", "Mauritius", "MUR"),
        CountryCurrency("MX", "Mexico", "MXN"),
        CountryCurrency("FM", "Micronesia", "USD"),
        CountryCurrency("MD", "Moldova", "MDL"),
        CountryCurrency("MC", "Monaco", "EUR"),
        CountryCurrency("MN", "Mongolia", "MNT"),
        CountryCurrency("ME", "Montenegro", "EUR"),
        CountryCurrency("MA", "Morocco", "MAD"),
        CountryCurrency("MZ", "Mozambique", "MZN"),
        CountryCurrency("MM", "Myanmar", "MMK"),
        CountryCurrency("NA", "Namibia", "NAD"),
        CountryCurrency("NR", "Nauru", "AUD"),
        CountryCurrency("NP", "Nepal", "NPR"),
        CountryCurrency("NL", "Netherlands", "EUR"),
        CountryCurrency("NZ", "New Zealand", "NZD"),
        CountryCurrency("NI", "Nicaragua", "NIO"),
        CountryCurrency("NE", "Niger", "XOF"),
        CountryCurrency("NG", "Nigeria", "NGN"),
        CountryCurrency("MK", "North Macedonia", "MKD"),
        CountryCurrency("NO", "Norway", "NOK"),
        CountryCurrency("OM", "Oman", "OMR"),
        CountryCurrency("PK", "Pakistan", "PKR"),
        CountryCurrency("PW", "Palau", "USD"),
        CountryCurrency("PS", "Palestine", "ILS"),
        CountryCurrency("PA", "Panama", "PAB"),
        CountryCurrency("PG", "Papua New Guinea", "PGK"),
        CountryCurrency("PY", "Paraguay", "PYG"),
        CountryCurrency("PE", "Peru", "PEN"),
        CountryCurrency("PH", "Philippines", "PHP"),
        CountryCurrency("PL", "Poland", "PLN"),
        CountryCurrency("PT", "Portugal", "EUR"),
        CountryCurrency("PR", "Puerto Rico", "USD"),
        CountryCurrency("QA", "Qatar", "QAR"),
        CountryCurrency("RO", "Romania", "RON"),
        CountryCurrency("RU", "Russia", "RUB"),
        CountryCurrency("RW", "Rwanda", "RWF"),
        CountryCurrency("KN", "Saint Kitts and Nevis", "XCD"),
        CountryCurrency("LC", "Saint Lucia", "XCD"),
        CountryCurrency("VC", "Saint Vincent and the Grenadines", "XCD"),
        CountryCurrency("WS", "Samoa", "WST"),
        CountryCurrency("SM", "San Marino", "EUR"),
        CountryCurrency("ST", "Sao Tome and Principe", "STN"),
        CountryCurrency("SA", "Saudi Arabia", "SAR"),
        CountryCurrency("SN", "Senegal", "XOF"),
        CountryCurrency("RS", "Serbia", "RSD"),
        CountryCurrency("SC", "Seychelles", "SCR"),
        CountryCurrency("SL", "Sierra Leone", "SLE"),
        CountryCurrency("SG", "Singapore", "SGD"),
        CountryCurrency("SK", "Slovakia", "EUR"),
        CountryCurrency("SI", "Slovenia", "EUR"),
        CountryCurrency("SB", "Solomon Islands", "SBD"),
        CountryCurrency("SO", "Somalia", "SOS"),
        CountryCurrency("ZA", "South Africa", "ZAR"),
        CountryCurrency("SS", "South Sudan", "SSP"),
        CountryCurrency("ES", "Spain", "EUR"),
        CountryCurrency("LK", "Sri Lanka", "LKR"),
        CountryCurrency("SD", "Sudan", "SDG"),
        CountryCurrency("SR", "Suriname", "SRD"),
        CountryCurrency("SE", "Sweden", "SEK"),
        CountryCurrency("CH", "Switzerland", "CHF"),
        CountryCurrency("SY", "Syria", "SYP"),
        CountryCurrency("TW", "Taiwan", "TWD"),
        CountryCurrency("TJ", "Tajikistan", "TJS"),
        CountryCurrency("TZ", "Tanzania", "TZS"),
        CountryCurrency("TH", "Thailand", "THB"),
        CountryCurrency("TL", "Timor-Leste", "USD"),
        CountryCurrency("TG", "Togo", "XOF"),
        CountryCurrency("TO", "Tonga", "TOP"),
        CountryCurrency("TT", "Trinidad and Tobago", "TTD"),
        CountryCurrency("TN", "Tunisia", "TND"),
        CountryCurrency("TR", "Turkey", "TRY"),
        CountryCurrency("TM", "Turkmenistan", "TMT"),
        CountryCurrency("TV", "Tuvalu", "AUD"),
        CountryCurrency("UG", "Uganda", "UGX"),
        CountryCurrency("UA", "Ukraine", "UAH"),
        CountryCurrency("AE", "United Arab Emirates", "AED"),
        CountryCurrency("GB", "United Kingdom", "GBP"),
        CountryCurrency("US", "United States", "USD"),
        CountryCurrency("UY", "Uruguay", "UYU"),
        CountryCurrency("UZ", "Uzbekistan", "UZS"),
        CountryCurrency("VU", "Vanuatu", "VUV"),
        CountryCurrency("VA", "Vatican City", "EUR"),
        CountryCurrency("VE", "Venezuela", "VES"),
        CountryCurrency("VN", "Vietnam", "VND"),
        CountryCurrency("YE", "Yemen", "YER"),
        CountryCurrency("ZM", "Zambia", "ZMW"),
        CountryCurrency("ZW", "Zimbabwe", "ZWL"),
    )

    private val COUNTRY_MAP: Map<String, CountryCurrency> = COUNTRIES.associateBy { it.code }

    private val TIMEZONE_TO_COUNTRY: Map<String, String> = mapOf(
        "Asia/Kuala_Lumpur" to "MY",
        "Asia/Kuching" to "MY",
        "Asia/Singapore" to "SG",
        "Asia/Jakarta" to "ID",
        "Asia/Makassar" to "ID",
        "Asia/Jayapura" to "ID",
        "Asia/Pontianak" to "ID",
        "Asia/Manila" to "PH",
        "Asia/Bangkok" to "TH",
        "Asia/Ho_Chi_Minh" to "VN",
        "Asia/Saigon" to "VN",
        "Asia/Brunei" to "BN",
        "Asia/Tokyo" to "JP",
        "Asia/Seoul" to "KR",
        "Asia/Shanghai" to "CN",
        "Asia/Hong_Kong" to "HK",
        "Asia/Taipei" to "TW",
        "Asia/Kolkata" to "IN",
        "Asia/Calcutta" to "IN",
        "Asia/Karachi" to "PK",
        "Asia/Dhaka" to "BD",
        "Asia/Dubai" to "AE",
        "Asia/Riyadh" to "SA",
        "Europe/London" to "GB",
        "Europe/Paris" to "FR",
        "Europe/Berlin" to "DE",
        "Europe/Madrid" to "ES",
        "Europe/Rome" to "IT",
        "Europe/Amsterdam" to "NL",
        "Europe/Zurich" to "CH",
        "Europe/Stockholm" to "SE",
        "Europe/Warsaw" to "PL",
        "Europe/Istanbul" to "TR",
        "Australia/Sydney" to "AU",
        "Australia/Melbourne" to "AU",
        "Australia/Brisbane" to "AU",
        "Australia/Perth" to "AU",
        "Pacific/Auckland" to "NZ",
        "America/New_York" to "US",
        "America/Chicago" to "US",
        "America/Denver" to "US",
        "America/Los_Angeles" to "US",
        "America/Toronto" to "CA",
        "America/Vancouver" to "CA",
        "America/Sao_Paulo" to "BR",
        "America/Mexico_City" to "MX",
        "Africa/Lagos" to "NG",
        "Africa/Johannesburg" to "ZA",
        "Africa/Cairo" to "EG",
    )

    fun countryFlag(iso2: String): String {
        val upper = iso2.trim().uppercase(Locale.US)
        if (upper.length != 2) return "🌐"
        val a = upper[0].code - 65 + 0x1F1E6
        val b = upper[1].code - 65 + 0x1F1E6
        if (a < 0x1F1E6 || b < 0x1F1E6) return "🌐"
        return String(Character.toChars(a)) + String(Character.toChars(b))
    }

    fun getCountry(code: String?): CountryCurrency {
        val upper = code?.trim()?.uppercase(Locale.US).orEmpty()
        return COUNTRY_MAP[upper] ?: COUNTRY_MAP["MY"] ?: CountryCurrency("MY", "Malaysia", "MYR")
    }

    fun guessCountryFromDevice(): String {
        val tz = runCatching { TimeZone.getDefault().id }.getOrNull()
        if (!tz.isNullOrBlank()) {
            TIMEZONE_TO_COUNTRY[tz]?.let { return it }
        }
        val localeRegion = runCatching { Locale.getDefault().country.uppercase(Locale.US) }.getOrNull()
        if (!localeRegion.isNullOrBlank() && COUNTRY_MAP.containsKey(localeRegion)) {
            return localeRegion
        }
        return "MY"
    }

    fun isZeroDecimalCurrency(currencyCode: String?): Boolean =
        ZERO_DECIMAL_CURRENCIES.contains(currencyCode?.trim()?.uppercase(Locale.US).orEmpty())

    fun convertFromMyr(
        amountMyr: Double,
        currencyCode: String?,
        rates: Map<String, Double> = FALLBACK_RATES_MYR,
    ): ConvertedMoney {
        val curr = currencyCode?.trim()?.uppercase(Locale.US).orEmpty().ifBlank { "MYR" }
        if (curr == "MYR") return ConvertedMoney(amountMyr, "MYR", fallbackToUsd = false)
        val rate = rates[curr] ?: FALLBACK_RATES_MYR[curr]
        if (rate != null && rate.isFinite() && rate > 0.0) {
            return ConvertedMoney(amountMyr * rate, curr, fallbackToUsd = false)
        }
        val usdRate = rates["USD"] ?: FALLBACK_RATES_MYR["USD"] ?: 0.225
        return ConvertedMoney(amountMyr * usdRate, "USD", fallbackToUsd = true)
    }

    fun convertToMyr(
        amountLocal: Double,
        currencyCode: String?,
        rates: Map<String, Double> = FALLBACK_RATES_MYR,
    ): Double {
        val curr = currencyCode?.trim()?.uppercase(Locale.US).orEmpty().ifBlank { "MYR" }
        if (curr == "MYR") return amountLocal
        val rate = rates[curr] ?: FALLBACK_RATES_MYR[curr] ?: rates["USD"] ?: FALLBACK_RATES_MYR["USD"] ?: 0.225
        return if (rate > 0.0) amountLocal / rate else amountLocal
    }

    fun formatMoney(amount: Double, currencyCode: String?): String {
        val curr = currencyCode?.trim()?.uppercase(Locale.US).orEmpty().ifBlank { "MYR" }
        val isZeroDec = isZeroDecimalCurrency(curr)
        val value = if (isZeroDec) amount.roundToLong().toDouble() else amount

        if (curr == "MYR") {
            return "RM ${String.format(Locale.US, "%.2f", value)}"
        }

        return runCatching {
            val nf = NumberFormat.getCurrencyInstance(Locale.getDefault())
            nf.currency = Currency.getInstance(curr)
            nf.minimumFractionDigits = if (isZeroDec) 0 else 2
            nf.maximumFractionDigits = if (isZeroDec) 0 else 2
            nf.format(value)
        }.getOrElse {
            if (isZeroDec) "$curr ${value.roundToInt()}" else "$curr ${String.format(Locale.US, "%.2f", value)}"
        }
    }

    fun formatFromMyr(
        amountMyr: Double,
        currencyCode: String?,
        rates: Map<String, Double> = FALLBACK_RATES_MYR,
    ): FormattedMoney {
        val conv = convertFromMyr(amountMyr, currencyCode, rates)
        return FormattedMoney(
            text = formatMoney(conv.amount, conv.currency),
            amount = conv.amount,
            currency = conv.currency,
            isMyr = conv.currency == "MYR",
        )
    }
}
