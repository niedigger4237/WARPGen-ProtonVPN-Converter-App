package com.niefigger.wptoolkit.generator.warp

import android.app.Application
import com.niefigger.wptoolkit.AndroidToolkitPreferences
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope

internal class AndroidWarpViewModel(application: Application) : AndroidViewModel(application) {
    private val dpi = WarpDpiTransport(application)
    val model = WarpViewModel(
        { name -> application.assets.open(name).bufferedReader().use { it.readText() } },
        viewModelScope,
        dpi::register,
        probe = com.niefigger.wptoolkit.generator.proton.AndroidNativeProbe.create(),
        network = { com.niefigger.wptoolkit.physicalNetwork(application) },
        accountStore = AndroidWarpAccountStore(application),
        masqueStore = AndroidMasqueAccountStore(application),
        strategyCache = androidMasqueCache(application),
        strategyNetwork = {
            androidMasqueNetwork(application) {
                application.getSystemService(android.net.ConnectivityManager::class.java)?.activeNetwork
            }
        },
        initialPreferences = AndroidToolkitPreferences(application).read()
    )

    override fun onCleared() {
        model.dispose()
        super.onCleared()
    }
}
