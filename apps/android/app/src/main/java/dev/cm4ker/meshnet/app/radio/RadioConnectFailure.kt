package dev.cm4ker.meshnet.app.radio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import dev.cm4ker.meshnet.app.text.OmmeshI18n

class BleConnectPermissionException(cause: Throwable? = null) :
    TransportException(OmmeshI18n.t("connect.error.blePermission"), cause)

/** A known-address connection needs CONNECT on S+, not SCAN or location. */
internal fun needsConnectGrant(sdk: Int): Boolean = sdk >= Build.VERSION_CODES.S

internal fun mayConnectBle(context: Context): Boolean =
    !needsConnectGrant(Build.VERSION.SDK_INT) ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
        PackageManager.PERMISSION_GRANTED

enum class RadioConnectFailure { TRANSIENT, BLUETOOTH_OFF, PAIRING, BLUETOOTH_PERMISSION, UNSUPPORTED_COMPANION }

internal fun radioConnectFailure(ble: Boolean, cause: Throwable?): RadioConnectFailure = when {
    !ble -> RadioConnectFailure.TRANSIENT
    cause is BleConnectPermissionException -> RadioConnectFailure.BLUETOOTH_PERMISSION
    cause is BluetoothOffException -> RadioConnectFailure.BLUETOOTH_OFF
    cause is NeedsPairingException -> RadioConnectFailure.PAIRING
    else -> RadioConnectFailure.TRANSIENT
}
