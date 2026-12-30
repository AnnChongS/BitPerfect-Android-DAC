package com.bitperfect.rootdac

import android.app.KeyguardManager
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.bitperfect.rootdac.usb.UsbAutoStartOutcome
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class UsbAttachTrampolineActivity : ComponentActivity() {

    private var attachJob: Job? = null
    private var attachSeq: Int = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        handleAttach(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAttach(intent)
    }

    private fun handleAttach(attachIntent: Intent?) {
        attachJob?.cancel()
        attachJob = null
        val seq = ++attachSeq

        val device = attachIntent?.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        val rootDacManager = (application as BitPerfectRootApp).rootDacManager
        val targetPkg = rootDacManager.resolveAutoLaunchPackageForUsbAttach(device)
        if (targetPkg == null) {
            openMainActivityAndFinish(attachIntent)
            return
        }

        Shell.getShell { shell ->
            if (seq != attachSeq || isFinishing || isDestroyed) return@getShell
            if (!shell.isRoot) {
                openMainActivityAndFinish(attachIntent)
                return@getShell
            }
            rootDacManager.onRootAccessConfirmed()
            if (rootDacManager.isBridgeActive()) {
                launchTargetAppAndFinish(targetPkg, attachIntent)
                return@getShell
            }

            attachJob?.cancel()
            attachJob = lifecycleScope.launch {
                val outcome = withTimeoutOrNull(6000L) {
                    val outcomeDeferred = async(start = CoroutineStart.UNDISPATCHED) {
                        rootDacManager.usbAutoStartOutcomes.first()
                    }
                    rootDacManager.handleUsbDeviceAttached(device, "trampoline")
                    if (rootDacManager.isBridgeActive()) {
                        outcomeDeferred.cancel()
                        UsbAutoStartOutcome.Success
                    } else {
                        outcomeDeferred.await()
                    }
                }
                if (seq != attachSeq || isFinishing || isDestroyed) return@launch
                if (outcome is UsbAutoStartOutcome.Success || rootDacManager.isBridgeActive()) {
                    launchTargetAppAndFinish(targetPkg, attachIntent)
                } else {
                    openMainActivityAndFinish(attachIntent)
                }
            }
        }
    }

    private fun launchTargetAppAndFinish(pkg: String, fallbackIntent: Intent?) {
        val launchIntent = packageManager.getLaunchIntentForPackage(pkg)
        if (launchIntent == null) {
            openMainActivityAndFinish(fallbackIntent)
            return
        }
        val keyguardLocked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        if (!keyguardLocked) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { startActivity(launchIntent) }
                .onFailure { openMainActivityAndFinish(fallbackIntent); return }
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
            finish()
            return
        }

        val rootDacManager = (application as BitPerfectRootApp).rootDacManager
        rootDacManager.launchPackageViaRoot(pkg, "trampoline_locked")
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        finish()
    }

    private fun openMainActivityAndFinish(attachIntent: Intent?) {
        val mainIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
            if (attachIntent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
                action = UsbManager.ACTION_USB_DEVICE_ATTACHED
                val dev = attachIntent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                if (dev != null) {
                    putExtra(UsbManager.EXTRA_DEVICE, dev)
                }
            }
        }
        runCatching { startActivity(mainIntent) }
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        finish()
    }
}
