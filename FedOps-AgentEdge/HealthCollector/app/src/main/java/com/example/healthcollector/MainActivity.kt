package com.example.healthcollector

import android.Manifest
import android.content.ActivityNotFoundException
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

class MainActivity : ComponentActivity() {

    private val vm: HealthCollectorViewModel by viewModels()

    private lateinit var healthPermissionLauncher:
            ActivityResultLauncher<Set<String>>

    private lateinit var locationPermissionLauncher:
            ActivityResultLauncher<Array<String>>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge()

        healthPermissionLauncher =
            registerForActivityResult(
                vm.healthConnectPermissionContract()
            ) {
                vm.syncHealthConnectDataIfPermissionsGranted()
            }

        locationPermissionLauncher =
            registerForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) {
                vm.syncEnvironmentData()
            }

        setContent {

            val healthConnectStatus by
            vm.healthConnectStatus.collectAsState()

            val healthSyncStatus by
            vm.healthSyncStatus.collectAsState()

            val healthSyncRange by
            vm.healthSyncRange.collectAsState()

            val environmentSyncStatus by
            vm.environmentSyncStatus.collectAsState()

            /*
             * MIT-BIH import status
             */
            val mitBihImportStatus by
            vm.mitBihImportStatus.collectAsState()

            val dbBrowserState by
            vm.dbBrowserState.collectAsState()

            val predictionInputState by
            vm.predictionInputState.collectAsState()

            val ecgViewerState by
            vm.ecgViewerState.collectAsState()

            HealthCollectorScreen(

                healthConnectStatus =
                    healthConnectStatus,

                healthSyncStatus =
                    healthSyncStatus,

                healthSyncRange =
                    healthSyncRange,

                environmentSyncStatus =
                    environmentSyncStatus,

                /*
                 * MIT-BIH
                 */
                mitBihImportStatus =
                    mitBihImportStatus,

                dbBrowserState =
                    dbBrowserState,

                predictionInputState =
                    predictionInputState,

                ecgViewerState =
                    ecgViewerState,

                onSelectHealthSyncRange =
                    vm::selectHealthSyncRange,

                onSyncHealthConnectData = {
                    vm.syncHealthConnectDataWithPermissionGate(
                        ::requestHealthConnectPermissions
                    )
                },

                onRequestLocationAndSyncEnvironment = {

                    if (
                        vm.hasLocationPermission()
                    ) {

                        vm.syncEnvironmentData()

                    } else {

                        locationPermissionLauncher.launch(
                            arrayOf(
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION
                            )
                        )
                    }
                },

                /*
                 * MIT-BIH
                 */
                onImportMitBihDemo =
                    vm::importMitBihDemo,

                onDeleteAllDatabaseRows =
                    vm::deleteAllDatabaseRows,

                onRefreshDatabase =
                    vm::refreshDatabaseBrowser,

                onSelectDatabaseTable =
                    vm::selectDatabaseTable,

                onPreviousDatabasePage =
                    vm::goToPreviousDatabasePage,

                onNextDatabasePage =
                    vm::goToNextDatabasePage,

                onRefreshPredictionInputs =
                    vm::refreshPredictionInputs,

                onLoadFirstEcg =
                    vm::loadFirstEcgBeat,

                onPreviousEcg =
                    vm::loadPreviousEcgBeat,

                onNextEcg =
                    vm::loadNextEcgBeat
            )
        }
    }

    private fun requestHealthConnectPermissions(
        permissions: Set<String>
    ) {

        if (
            !vm.canRequestHealthConnectPermissions()
        ) {

            vm.markHealthConnectPermissionRequestUnavailable(
                "Health Connect 앱이 없거나 업데이트가 필요합니다"
            )

            return
        }

        try {

            healthPermissionLauncher.launch(
                permissions
            )

        } catch (
            t: ActivityNotFoundException
        ) {

            vm.markHealthConnectPermissionRequestUnavailable(
                "권한 화면을 열 수 없습니다"
            )

        } catch (
            t: Throwable
        ) {

            vm.markHealthConnectPermissionRequestUnavailable(
                t.message
                    ?: t::class.java.simpleName
            )
        }
    }

    override fun onResume() {
        super.onResume()

        vm.refreshHealthConnectStatus()
    }
}