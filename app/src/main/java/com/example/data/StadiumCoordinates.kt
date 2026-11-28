package com.example.data

data class GeoPoint(
    val latitude: Double,
    val longitude: Double,
    val forceIndoor: Boolean = false,
    val altitudeFeet: Int = 0
)

object StadiumCoordinates {

    private val cityLookup: Map<String, GeoPoint> = mapOf(
        // NFL & Major US Outdoor / Mountain Cities
        "orchard park" to GeoPoint(42.7738, -78.7870, altitudeFeet = 853),
        "buffalo" to GeoPoint(42.7738, -78.7870, altitudeFeet = 600),
        "miami gardens" to GeoPoint(25.9580, -80.2389, altitudeFeet = 10),
        "miami" to GeoPoint(25.9580, -80.2389, altitudeFeet = 10),
        "foxborough" to GeoPoint(42.0909, -71.2643, altitudeFeet = 290),
        "east rutherford" to GeoPoint(40.8128, -74.0742, altitudeFeet = 10),
        "baltimore" to GeoPoint(39.2780, -76.6227, altitudeFeet = 33),
        "cincinnati" to GeoPoint(39.0955, -84.5161, altitudeFeet = 482),
        "cleveland" to GeoPoint(41.5061, -81.6995, altitudeFeet = 653),
        "pittsburgh" to GeoPoint(40.4468, -80.0158, altitudeFeet = 730),
        "jacksonville" to GeoPoint(30.3240, -81.6373, altitudeFeet = 16),
        "nashville" to GeoPoint(36.1665, -86.7713, altitudeFeet = 597),
        "denver" to GeoPoint(39.7439, -105.0201, altitudeFeet = 5280),
        "kansas city" to GeoPoint(39.0489, -94.4839, altitudeFeet = 820),
        "philadelphia" to GeoPoint(39.9008, -75.1675, altitudeFeet = 39),
        "landover" to GeoPoint(38.9076, -76.8645, altitudeFeet = 200),
        "washington" to GeoPoint(38.9076, -76.8645, altitudeFeet = 200),
        "chicago" to GeoPoint(41.8623, -87.6167, altitudeFeet = 594),
        "green bay" to GeoPoint(44.5013, -88.0622, altitudeFeet = 640),
        "tampa" to GeoPoint(27.9759, -82.5033, altitudeFeet = 48),
        "charlotte" to GeoPoint(35.2258, -80.8528, altitudeFeet = 751),
        "santa clara" to GeoPoint(37.4032, -121.9698, altitudeFeet = 75),
        "seattle" to GeoPoint(47.5952, -122.3316, altitudeFeet = 20),
        // Major FBS College, Mountain & ATP/WTA Tour / Challenger Cities
        "ann arbor" to GeoPoint(42.2658, -83.7487, altitudeFeet = 880),
        "columbus" to GeoPoint(40.0017, -83.0197, altitudeFeet = 760),
        "state college" to GeoPoint(40.8122, -77.8561, altitudeFeet = 1150),
        "tuscaloosa" to GeoPoint(33.2080, -87.5504, altitudeFeet = 223),
        "athens" to GeoPoint(33.9498, -83.3733, altitudeFeet = 636),
        "baton rouge" to GeoPoint(30.4120, -91.1838, altitudeFeet = 56),
        "austin" to GeoPoint(30.2836, -97.7325, altitudeFeet = 489),
        "norman" to GeoPoint(35.2059, -97.4423, altitudeFeet = 1171),
        "knoxville" to GeoPoint(35.9550, -83.9250, altitudeFeet = 886),
        "south bend" to GeoPoint(41.6984, -86.2339, altitudeFeet = 712),
        "eugene" to GeoPoint(44.0582, -123.0685, altitudeFeet = 430),
        "los angeles" to GeoPoint(34.0141, -118.2879, altitudeFeet = 305),
        "pasadena" to GeoPoint(34.1613, -118.1676, altitudeFeet = 863),
        "madison" to GeoPoint(43.0700, -89.4127, altitudeFeet = 873),
        "iowa city" to GeoPoint(41.6586, -91.5511, altitudeFeet = 669),
        "lincoln" to GeoPoint(40.8206, -96.7056, altitudeFeet = 1175),
        "salt lake city" to GeoPoint(40.7600, -111.8489, altitudeFeet = 4226),
        "provo" to GeoPoint(40.2575, -111.6545, altitudeFeet = 4551),
        "boulder" to GeoPoint(40.0095, -105.2669, altitudeFeet = 5328),
        "laramie" to GeoPoint(41.3114, -105.5680, altitudeFeet = 7220),
        "colorado springs" to GeoPoint(38.9969, -104.8436, altitudeFeet = 6035),
        "albuquerque" to GeoPoint(35.0672, -106.6283, altitudeFeet = 5312),
        "boston" to GeoPoint(42.3467, -71.0972, altitudeFeet = 20),
        "new york" to GeoPoint(40.7500, -73.8458, altitudeFeet = 33),
        "san francisco" to GeoPoint(37.7786, -122.3893, altitudeFeet = 52),
        "san diego" to GeoPoint(32.7076, -117.1570, altitudeFeet = 62),
        "st. louis" to GeoPoint(38.6226, -90.1928, altitudeFeet = 466),
        "indian wells" to GeoPoint(33.7238, -116.3057, altitudeFeet = 98),
        "charleston" to GeoPoint(32.8617, -79.9022, altitudeFeet = 20),
        "montreal" to GeoPoint(45.5328, -73.6272, altitudeFeet = 118),
        "toronto" to GeoPoint(43.7717, -79.5119, altitudeFeet = 249),
        "london" to GeoPoint(51.4343, -0.2145, altitudeFeet = 135),
        "paris" to GeoPoint(48.8472, 2.2492, altitudeFeet = 115),
        "melbourne" to GeoPoint(-37.8216, 144.9785, altitudeFeet = 45),
        "madrid" to GeoPoint(40.3688, -3.6844, altitudeFeet = 2155),
        "barcelona" to GeoPoint(41.3931, 2.1175, altitudeFeet = 150),
        "monte carlo" to GeoPoint(43.7517, 7.4408, altitudeFeet = 95),
        "rome" to GeoPoint(41.9281, 12.4557, altitudeFeet = 69),
        "parma" to GeoPoint(44.8015, 10.3279, altitudeFeet = 197),
        "stuttgart" to GeoPoint(48.7989, 9.1670, forceIndoor = true, altitudeFeet = 810),
        "rouen" to GeoPoint(49.4432, 1.0999, forceIndoor = true, altitudeFeet = 80),
        "oeiras" to GeoPoint(38.7031, -9.2512, altitudeFeet = 115),
        "antalya" to GeoPoint(36.8969, 30.7133, altitudeFeet = 100),
        "buenos aires" to GeoPoint(-34.5761, -58.4239, altitudeFeet = 82),
        "santiago" to GeoPoint(-33.4000, -70.5000, altitudeFeet = 1870),
        "bogota" to GeoPoint(4.6580, -74.0840, altitudeFeet = 8660),
        "turin" to GeoPoint(45.0418, 7.6515, forceIndoor = true, altitudeFeet = 784),
        "malaga" to GeoPoint(36.6850, -4.4608, forceIndoor = true, altitudeFeet = 36),
        // Known Dome / Retractable Indoor Cities
        "arlington" to GeoPoint(32.7473, -97.0945, forceIndoor = true, altitudeFeet = 604),
        "atlanta" to GeoPoint(33.7554, -84.4010, forceIndoor = true, altitudeFeet = 1050),
        "detroit" to GeoPoint(42.3400, -83.0456, forceIndoor = true, altitudeFeet = 600),
        "houston" to GeoPoint(29.6847, -95.4107, forceIndoor = true, altitudeFeet = 50),
        "indianapolis" to GeoPoint(39.7601, -86.1639, forceIndoor = true, altitudeFeet = 715),
        "inglewood" to GeoPoint(33.9535, -118.3390, forceIndoor = true, altitudeFeet = 131),
        "las vegas" to GeoPoint(36.0909, -115.1833, forceIndoor = true, altitudeFeet = 2001),
        "minneapolis" to GeoPoint(44.9736, -93.2575, forceIndoor = true, altitudeFeet = 830),
        "new orleans" to GeoPoint(29.9511, -90.0812, forceIndoor = true, altitudeFeet = 7),
        "glendale" to GeoPoint(33.5276, -112.2626, forceIndoor = true, altitudeFeet = 1150)
    )

    fun resolve(city: String): GeoPoint? {
        val normalized = city.trim().lowercase()
        if (normalized.length < 3) return null
        cityLookup[normalized]?.let { return it }
        return cityLookup.entries.firstOrNull { (key, _) ->
            normalized == key || normalized.startsWith("$key,") || normalized.endsWith(" $key")
        }?.value
    }
}
