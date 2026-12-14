/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import org.openhaylou.android.ui.OpenHaylouApp
import org.openhaylou.android.ui.OpenHaylouViewModel
import org.openhaylou.android.ui.theme.OpenHaylouExpressiveTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val appContainer = (application as OpenHaylouApplication)
        val vmFactory = OpenHaylouViewModel.Factory(appContainer.deviceRepository)

        setContent {
            OpenHaylouExpressiveTheme {
                val viewModel: OpenHaylouViewModel = viewModel(factory = vmFactory)
                OpenHaylouApp(viewModel = viewModel)
            }
        }
    }
}
