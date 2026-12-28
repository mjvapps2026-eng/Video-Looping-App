package app.videolooper

import android.app.Activity
import android.content.Context
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.libraries.ads.mobile.sdk.MobileAds
import com.google.android.libraries.ads.mobile.sdk.banner.AdSize
import com.google.android.libraries.ads.mobile.sdk.banner.AdView
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAd
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdRequest
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.initialization.InitializationConfig
import com.google.android.ump.ConsentInformation.PrivacyOptionsRequirementStatus
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Asks for ad consent where the law requires it, and starts the ads library only once allowed. */
object Ads {
    private const val TAG = "VideoLooperAds"
    private var starting = false

    var ready by mutableStateOf(false)
        private set

    /** True where people must be able to change their consent later, such as in the EEA. */
    var privacyOptionsRequired by mutableStateOf(false)
        private set

    fun start(activity: Activity) {
        val consent = UserMessagingPlatform.getConsentInformation(activity)
        fun update() {
            privacyOptionsRequired =
                consent.privacyOptionsRequirementStatus == PrivacyOptionsRequirementStatus.REQUIRED
            if (consent.canRequestAds()) initialize(activity.applicationContext)
        }
        consent.requestConsentInfoUpdate(
            activity,
            ConsentRequestParameters.Builder().build(),
            {
                UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) { error ->
                    if (error != null) Log.w(TAG, "Consent form: ${error.message}")
                    update()
                }
            },
            { error ->
                Log.w(TAG, "Consent check: ${error.message}")
                update()
            },
        )
        update() // consent given in an earlier session still counts
    }

    fun showPrivacyOptions(activity: Activity) {
        UserMessagingPlatform.showPrivacyOptionsForm(activity) { error ->
            if (error != null) Log.w(TAG, "Privacy options: ${error.message}")
        }
    }

    private fun initialize(context: Context) {
        if (starting) return
        starting = true
        CoroutineScope(Dispatchers.IO).launch {
            MobileAds.initialize(context, InitializationConfig.Builder(BuildConfig.ADMOB_APP_ID).build()) {}
            launch(Dispatchers.Main) { ready = true }
        }
    }

    fun load(view: AdView, onResult: (Boolean) -> Unit) {
        view.loadAd(
            BannerAdRequest.Builder(BuildConfig.BANNER_AD_UNIT_ID, AdSize.BANNER).build(),
            object : AdLoadCallback<BannerAd> { // called on a background thread
                override fun onAdLoaded(ad: BannerAd) {
                    Log.i(TAG, "Banner loaded")
                    view.post { onResult(true) }
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    Log.w(TAG, "Banner failed: $adError")
                    view.post { onResult(false) }
                }
            },
        )
    }
}

/**
 * The smallest standard banner, 320 x 50. Its space is held while it loads, so buttons do not move
 * under someone's finger, and given back if there is no ad.
 */
@Composable
fun TopBanner() {
    var failed by remember { mutableStateOf(false) }
    if (failed) return
    Box(Modifier.fillMaxWidth().height(58.dp).padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
        if (Ads.ready) {
            val context = LocalContext.current
            val view = remember { AdView(context) }
            LaunchedEffect(view) { Ads.load(view) { loaded -> failed = !loaded } }
            DisposableEffect(view) { onDispose { view.destroy() } }
            AndroidView(factory = { view }, modifier = Modifier.size(320.dp, 50.dp))
        }
    }
}
