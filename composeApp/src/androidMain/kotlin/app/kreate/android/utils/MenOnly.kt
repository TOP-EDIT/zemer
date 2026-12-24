package app.kreate.android.utils

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.util.Locale

/**
 * Music+: "only male singers", when the customer's store chose it in the KosherSafe portal.
 *
 * KosherSafe on the same phone answers whether it is on, plus extra names from the server
 * (content://com.kosherphone.app.musicrules/rules). Songs whose artist (or title, e.g.
 * "feat. ...") names a female singer from the list, or that carry a word such as "זמרת",
 * are not shown in lists and are skipped by the player.
 *
 * It is a list, not voice recognition: a singer who isn't on the list yet passes until she is
 * added (on the server, no app update needed). Without KosherSafe it is simply off.
 */
object MenOnly {

    private val URI: Uri = Uri.parse( "content://com.kosherphone.app.musicrules/rules" )
    private const val REFRESH_MS = 3 * 60 * 1000L

    /** Well-known female singers (both spellings). The server list adds to this. */
    private val BUILT_IN = listOf(
        "נועה קירל", "Noa Kirel", "עדן בן זקן", "Eden Ben Zaken", "שרית חדד", "Sarit Hadad",
        "ריטה", "Rita", "עפרה חזה", "Ofra Haza", "נטע ברזילי", "Netta", "מירי מסיקה", "Miri Mesika",
        "שירי מימון", "Shiri Maimon", "נינט טייב", "Ninet Tayeb", "קרן פלס", "Keren Peles",
        "דנה אינטרנשיונל", "Dana International", "אחינועם ניני", "Achinoam Nini", "ירדנה ארזי",
        "זהבה בן", "Zehava Ben", "אגם בוחבוט", "Agam Buhbut", "אנה זק", "Anna Zak", "נסרין קדרי",
        "מאיה בוסקילה", "Maya Buskila", "רוני דלומי", "Roni Dalumi", "יהודית רביץ", "חוה אלברשטיין",
        "Taylor Swift", "Adele", "Beyoncé", "Beyonce", "Rihanna", "Dua Lipa", "Ariana Grande",
        "Billie Eilish", "Shakira", "Lady Gaga", "Katy Perry", "Selena Gomez", "Celine Dion",
        "Whitney Houston", "Miley Cyrus", "Olivia Rodrigo", "Sabrina Carpenter", "Nicki Minaj",
    )
    /** Words in an artist name or title that mark a female voice. */
    private val WORDS = listOf(
        "זמרת", "מקהלת בנות", "מקהלת נשים", "female vocal", "girls choir", "women's choir", "womens choir",
    )

    @Volatile private var on = false
    @Volatile private var names: List<String> = emptyList()
    /** Songs and singers this customer asked to block (KosherSafe portal), whatever [on] is. */
    private class Block( val id: String, val artists: List<String>, val titles: List<String> )
    @Volatile private var blocks: List<Block> = emptyList()
    /** "Only these singers": every spelling of the singers that stay. Empty = everyone (the usual). */
    @Volatile private var only: Set<String> = emptySet()
    @Volatile private var loadedAt = 0L
    @Volatile private var app: Context? = null

    fun init( context: Context ) {
        app = context.applicationContext
        load() // a quick local question to KosherSafe
        try { // KosherSafe tells when the store changed something
            context.applicationContext.contentResolver.registerContentObserver( URI, false,
                object : ContentObserver( Handler( Looper.getMainLooper() ) ) {
                    override fun onChange( selfChange: Boolean ) {
                        Thread( { load() }, "menonly" ).start()
                    }
                } )
        } catch( e: Exception ) { /* no KosherSafe: nothing to follow */ }
    }

    private fun load() {
        val c = app ?: return
        loadedAt = System.currentTimeMillis()
        try {
            c.contentResolver.query( URI, null, null, null, null )?.use { cur ->
                if( cur.moveToFirst() ) {
                    on = cur.getInt( 0 ) == 1
                    val extra = cur.getString( 1 ).orEmpty()
                        .split( ',' ).map { it.trim() }.filter { it.isNotEmpty() }
                    names = ( BUILT_IN + extra ).map { norm( it ) }.distinct()
                    val json = if( cur.columnCount > 2 ) cur.getString( 2 ).orEmpty() else ""
                    blocks = parse( json )
                    only = parseOnly( json )
                    return
                }
            }
            on = false
            blocks = emptyList()
            only = emptySet()
        } catch( e: Exception ) {
            on = false // no KosherSafe (or an older one): off
            blocks = emptyList()
            only = emptySet()
        }
    }

    /** {"key":{"kind":"song"|"artist","id":..,"artist":..,"artist2":..,"title":..,"title2":..}} */
    private fun parse( json: String ): List<Block> {
        if( json.isBlank() ) return emptyList()
        val o = JSONObject( json )
        return o.keys().asSequence().mapNotNull { k ->
            val b = o.optJSONObject( k ) ?: return@mapNotNull null
            if( b.optString( "kind" ) == "only" ) return@mapNotNull null // see parseOnly
            fun words( vararg f: String ) = f.map { plain( b.optString( it ) ) }.filter { it.length > 1 }.distinct()
            val artists = words( "artist", "artist2" )
            if( b.optString( "kind" ) == "artist" )
                if( artists.isEmpty() ) null else Block( "", artists, emptyList() )
            else
                Block( b.optString( "id" ), artists, words( "title", "title2" ) )
                    .takeIf { it.id.isNotEmpty() || ( it.artists.isNotEmpty() && it.titles.isNotEmpty() ) }
        }.toList()
    }

    /** The entries {"kind":"only","artist":..,"artist2":..}: the singers that stay on this phone. */
    internal fun parseOnly( json: String ): Set<String> {
        if( json.isBlank() ) return emptySet()
        val o = JSONObject( json )
        return o.keys().asSequence().mapNotNull { o.optJSONObject( it ) }
            .filter { it.optString( "kind" ) == "only" }
            .flatMap { sequenceOf( it.optString( "artist" ), it.optString( "artist2" ) ) }
            .map { plain( it ) }.filter { it.length > 1 }.toSet()
    }

    private val BETWEEN_SINGERS = Regex( "[,;&/•|+]|\\sו-|\\s(?:and|x|feat\\.?|ft\\.?|with)\\s", RegexOption.IGNORE_CASE )
    private val CHANNEL_WORDS = Regex( " (?:topic|official|official channel|הערוץ הרשמי|ערוץ רשמי)$" )

    /**
     * One of the singers of this song is one of [allowed]. The whole name has to match: "אפרת בן צור"
     * is not "בן צור". The title is not asked, anybody can write a famous name there.
     */
    internal fun sungBy( artists: String?, allowed: Set<String> ): Boolean =
        artists.orEmpty().split( BETWEEN_SINGERS )
            .any { plain( it ).replace( CHANNEL_WORDS, "" ) in allowed }

    /** Letters and digits only, so "Song (Live)" and "Song - Live" read the same. */
    private fun plain( s: String ) =
        s.lowercase( Locale.ROOT ).replace( Regex( "[\\u0591-\\u05C7'\"׳״’]" ), "" )
            .replace( Regex( "[^\\p{L}\\p{N}]+" ), " " ).trim()

    /**
     * A blocked singer: named among the artists, or in the title ("feat. ...").
     * A blocked song: the very same recording, or the same title together with the same singer.
     * A title alone never blocks, so another singer's song of the same name stays.
     */
    private fun customerBlocked( id: String?, title: String?, artists: String? ): Boolean {
        val list = blocks
        if( list.isEmpty() ) return false
        val a = plain( artists.orEmpty() )
        val t = plain( title.orEmpty() )
        return list.any { b ->
            val singer = b.artists.any { hasWord( a, it ) || hasWord( t, it ) }
            if( b.titles.isEmpty() && b.id.isEmpty() ) singer
            else ( b.id.isNotEmpty() && b.id == id ) || ( singer && b.titles.any { hasWord( t, it ) } )
        }
    }

    private fun refreshIfOld() {
        if( System.currentTimeMillis() - loadedAt > REFRESH_MS ) {
            loadedAt = System.currentTimeMillis()
            Thread( { load() }, "menonly" ).start()
        }
    }

    private fun norm( s: String ) = s.lowercase( Locale.ROOT ).replace( Regex( "\\s+" ), " " ).trim()

    /** [w] appears in [s] as a whole word (no letter or digit glued to it). */
    private fun hasWord( s: String, w: String ): Boolean {
        var i = s.indexOf( w )
        while( i >= 0 ) {
            val end = i + w.length
            val before = i == 0 || !s[i - 1].isLetterOrDigit()
            val after = end >= s.length || !s[end].isLetterOrDigit()
            if( before && after ) return true
            i = s.indexOf( w, i + 1 )
        }
        return false
    }

    /** True when this song should not be shown or played on this phone. */
    fun blocked( title: String?, artists: String?, id: String? = null ): Boolean {
        refreshIfOld()
        if( customerBlocked( id, title, artists ) ) return true
        val stay = only
        if( stay.isNotEmpty() && !sungBy( artists, stay ) ) return true
        if( !on ) return false
        val a = norm( artists.orEmpty() )
        val t = norm( title.orEmpty() )
        for( n in names ) if( hasWord( a, n ) || hasWord( t, n ) ) return true
        for( w in WORDS ) if( a.contains( w ) || t.contains( w ) ) return true
        return false
    }
}
