package com.skillexchange.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VietnamCitiesTest {

    @Test
    fun `catalog contains exactly 34 unique provinces grouped across 3 regions`() {
        assertEquals(34, VietnamCities.ALL.size)
        assertEquals(34, VietnamCities.ALL.map { it.name }.toSet().size)

        val grouped = VietnamCities.groupByRegion(VietnamCities.ALL).toMap()
        assertEquals(15, grouped[VietnamRegion.NORTH]?.size)
        assertEquals(11, grouped[VietnamRegion.CENTRAL]?.size)
        assertEquals(8, grouped[VietnamRegion.SOUTH]?.size)
    }

    @Test
    fun `canonical name for Ho Chi Minh City is TP Ho Chi Minh`() {
        assertTrue(VietnamCities.ALL.any { it.name == "TP. Hồ Chí Minh" })
        assertTrue(VietnamCities.ALL.none { it.name == "TP.HCM" })
        assertEquals("TP. Hồ Chí Minh", VietnamCities.resolveCanonicalName("TP.HCM"))
        assertEquals("TP. Hồ Chí Minh", VietnamCities.resolveCanonicalName("tphcm"))
        assertEquals("TP. Hồ Chí Minh", VietnamCities.resolveCanonicalName("Hồ Chí Minh"))
        assertEquals("TP. Hồ Chí Minh", VietnamCities.resolveCanonicalName("Sài Gòn"))
    }

    @Test
    fun `search supports accented, unaccented, compact, and abbreviation queries`() {
        assertEquals("Hà Nội", VietnamCities.search("ha noi").first().name)
        assertEquals("Hà Nội", VietnamCities.search("hanoi").first().name)
        assertEquals("Hà Nội", VietnamCities.search("hn").first().name)
        assertEquals("TP. Hồ Chí Minh", VietnamCities.search("hcm").first().name)
        assertEquals("TP. Hồ Chí Minh", VietnamCities.search("sai gon").first().name)
        assertEquals("Đà Nẵng", VietnamCities.search("da nang").first().name)
        assertEquals("Đắk Lắk", VietnamCities.search("dak lak").first().name)
        assertEquals("Huế", VietnamCities.search("hue").first().name)
    }

    @Test
    fun `old merged province names are not included`() {
        assertTrue(VietnamCities.search("Bình Dương").isEmpty())
        assertTrue(VietnamCities.search("Quảng Nam").isEmpty())
        assertTrue(VietnamCities.search("Hải Dương").isEmpty())
        assertNull(VietnamCities.resolveCanonicalName("Bình Dương"))
    }

    @Test
    fun `resolveCanonicalName handles prefixes and blank input safely`() {
        assertEquals("Hà Nội", VietnamCities.resolveCanonicalName("Thành phố Hà Nội"))
        assertEquals("Nghệ An", VietnamCities.resolveCanonicalName("Tỉnh Nghệ An"))
        assertEquals("Đà Nẵng", VietnamCities.resolveCanonicalName("  tp. da nang "))
        assertNull(VietnamCities.resolveCanonicalName(null))
        assertNull(VietnamCities.resolveCanonicalName("   "))
    }
}
