package com.example

import android.app.Application
import com.example.data.local.AppDatabase
import com.example.data.repository.SettingsStore
import com.example.data.repository.VeloRepository
import com.example.engine.AutomationCoordinator
import com.example.service.PermissionHelper

class VeloRunnerApp : Application() {

    lateinit var database: AppDatabase
        private set

    lateinit var repository: VeloRepository
        private set

    lateinit var settingsStore: SettingsStore
        private set

    lateinit var coordinator: AutomationCoordinator
        private set

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.getInstance(this)
        repository = VeloRepository(
            profileDao = database.browserProfileDao(),
            csvDatasetDao = database.csvDatasetDao(),
            csvRowDao = database.csvRowDao(),
            reportDao = database.reportDao()
        )
        settingsStore = SettingsStore(this)
        coordinator = AutomationCoordinator(
            context = this,
            repository = repository,
            settingsStore = settingsStore
        )
        coordinator.resetArmedOnColdStart()
        PermissionHelper.requestNotificationListenerRebind(this)
    }
}
