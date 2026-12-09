package app.kreate.android.service.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.common.C
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import app.kreate.di.clearCachedStreamUrlOf
import java.io.IOException


@UnstableApi
class ErrorHandlingPolicy : DefaultLoadErrorHandlingPolicy(){

    // TODO: Inspect error to determine eligibility
    override fun isEligibleForFallback( exception: IOException ): Boolean = true

    /** Music+: YouTube refused the address (expired, or made on another network): ask for a new one. */
    override fun getRetryDelayMsFor( loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo ): Long {
        var e: Throwable? = loadErrorInfo.exception
        while( e != null ) {
            if( e is HttpDataSource.InvalidResponseCodeException && e.responseCode in REFUSED ) {
                loadErrorInfo.loadEventInfo.dataSpec.key?.let( ::clearCachedStreamUrlOf )
                return if( loadErrorInfo.errorCount <= 2 ) 500L else C.TIME_UNSET
            }
            e = e.cause
        }
        return super.getRetryDelayMsFor( loadErrorInfo )
    }

    private companion object {
        val REFUSED = setOf( 403, 404, 410 )
    }
}