package com.omnifiles.app

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.omnifiles.core.jobs.TrashScheduler
import com.omnifiles.core.vault.VaultStore
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class OmniApp : Application(), Configuration.Provider {
    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var vault: VaultStore

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

    override fun onCreate() {
        super.onCreate() // Hilt injects workerFactory here
        TrashScheduler.schedule(this) // daily Recycle Bin clean-up (items older than 30 days)
        vault.clearPreviews() // decrypted preview files never survive an app restart
    }
}
