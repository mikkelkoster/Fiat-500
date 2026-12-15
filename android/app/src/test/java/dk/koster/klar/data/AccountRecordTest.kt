package dk.koster.klar.data

import dk.koster.klar.core.Brand
import dk.koster.klar.core.UconnectAccount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The record inside the encryption: the same fields and raw values as the iOS Keychain item. */
class AccountRecordTest {
    @Test
    fun roundTrips() {
        val account = UconnectAccount("owner@example.com", "pä\"ss", "0042", Brand.ALFA_ROMEO, Brand.Region.ASIA)
        val text = KeystoreAccountStore.encode(account)
        assertEquals(account, KeystoreAccountStore.decode(text))
        assertEquals(true, text.contains("\"brand\":\"alfaRomeo\"") && text.contains("\"region\":\"asia\""))
    }

    @Test
    fun missingBrandAndRegionMeanFiatInEurope() {
        val account = KeystoreAccountStore.decode("""{"email":"a@b.c","password":"p","pin":"1234"}""")
        assertEquals(Brand.FIAT, account?.brand)
        assertEquals(Brand.Region.EUROPE, account?.region)
        assertNull(KeystoreAccountStore.decode("""{"email":"a@b.c","password":"p"}"""))
    }
}
