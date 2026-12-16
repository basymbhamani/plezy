package com.edde746.plezy.car

import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.R as CarAppR
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator

/**
 * Plezy's face on an Android Auto head unit (phone projection).
 *
 * The POI category is deliberate: it is one of the two categories current
 * Android Auto gives a drawable [android.view.Surface] to (the dedicated video
 * category is still rolling out), which is the whole point — [PlezyCarScreen]
 * spends that surface on the picture instead of on rows and lists.
 */
class PlezyCarAppService : CarAppService() {
  override fun createHostValidator(): HostValidator {
    return if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
      HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
    } else {
      HostValidator.Builder(applicationContext)
        .addAllowedHosts(CarAppR.array.hosts_allowlist_sample)
        .build()
    }
  }

  override fun onCreateSession(): Session =
    object : Session() {
      override fun onCreateScreen(intent: Intent): Screen = PlezyCarScreen(carContext)
    }
}