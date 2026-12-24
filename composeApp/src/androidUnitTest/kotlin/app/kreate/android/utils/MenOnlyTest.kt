package app.kreate.android.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** "Only these singers": names as YouTube Music really writes them. */
@RunWith( RobolectricTestRunner::class )
@Config( manifest = Config.NONE, sdk = [34], application = android.app.Application::class )
class MenOnlyTest {

    private val stay = MenOnly.parseOnly( """{
        "a":{"kind":"only","artist":"איתי לוי","artist2":"Itay Levi"},
        "b":{"kind":"only","artist":"בן צור","artist2":"Ben Zur"},
        "c":{"kind":"only","artist":"פאר טסי","artist2":"Peer Tasi"},
        "d":{"kind":"only","artist":"נדב חנציס"},
        "e":{"kind":"artist","artist":"Ed Sheeran"}}""" )

    @Test
    fun listIsRead() {
        assertEquals( 7, stay.size )
        assertTrue( MenOnly.parseOnly( "" ).isEmpty() )
        assertTrue( MenOnly.parseOnly( """{"e":{"kind":"artist","artist":"Ed Sheeran"}}""" ).isEmpty() )
    }

    @Test
    fun theirSongsStay() {
        listOf(
            "איתי לוי", "Itay Levi", "Mor & Itay Levi", "Mor ו-Itay Levi", "Ben Zur", "פאר טסי", "Peer Tasi",
            "פאר טסי ו-חנן בן ארי", "נדב חנציס & אופק אדנק", "נדב חנציס\u200F, דודו אהרון ו-היסטריה",
            "Peer Tasi - Topic", "פאר טסי הערוץ הרשמי", "\u202Bבן צור\u202C",
        ).forEach { assertTrue( it, MenOnly.sungBy( it, stay ) ) }
    }

    @Test
    fun everybodyElseIsBlocked() {
        listOf(
            null, "", "אפרת בן צור", "אבי בירהן בן צור", "חנן בן ארי", "עומר אדם", "Ed Sheeran", "Mor",
            "איתי לוי קאבר", "לוי", "Ben Zuri",
        ).forEach { assertFalse( it.toString(), MenOnly.sungBy( it, stay ) ) }
    }
}
