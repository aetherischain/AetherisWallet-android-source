package com.litewallet.tools.util

import com.breadwallet.tools.util.BRConstants
import org.junit.Assert.assertEquals
import org.junit.Test

class BRConstantsTest {

    @Test
    fun `validate Aetheris symbol constant`() {
        assertEquals("aeth", BRConstants.litecoinLowercase)
        assertEquals("AETH", BRConstants.litecoinUppercase)
    }

    @Test
    fun `validate App external URL constant`() {
        assertEquals("https://twitter.com/aetherischain", BRConstants.TWITTER_LINK)
        assertEquals("https://www.instagram.com/aetherischain", BRConstants.INSTAGRAM_LINK)
        assertEquals("https://aetherischain.com", BRConstants.WEB_LINK)
        assertEquals("https://aetherischain.com/privacy", BRConstants.TOS_LINK)
        assertEquals("https://www.bitrefill.com/", BRConstants.BITREFILL_AFFILIATE_LINK)
        assertEquals(
                "https://aetherischain.com/contacts/",
                BRConstants.CUSTOMER_SUPPORT_LINK
        )
    }
}
