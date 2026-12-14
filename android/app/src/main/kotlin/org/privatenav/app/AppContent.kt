package org.privatenav.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import org.privatenav.app.ui.onboarding.AllowLocationScreen
import org.privatenav.app.ui.onboarding.ChooseServerScreen
import org.privatenav.app.ui.onboarding.OnboardingViewModel
import org.privatenav.app.ui.onboarding.WelcomeScreen

/** Renders the top screen of the router. */
@Composable
fun AppContent(graph: AppGraph, router: AppRouter, screen: Screen) {
    when (screen) {
        Screen.Welcome -> WelcomeScreen(onStart = { router.go(Screen.ChooseServer) })
        Screen.ChooseServer -> ChooseServerScreen(onboardingVm(graph, router))
        Screen.AllowLocation -> AllowLocationScreen(onboardingVm(graph, router), onWhatWeSend = { router.go(Screen.WhatWeSend) })
        else -> Box(Modifier.fillMaxSize()) { Text(screen.toString()) }
    }
}

@Composable
private fun onboardingVm(graph: AppGraph, router: AppRouter): OnboardingViewModel =
    viewModel(key = "onboarding", factory = factory { OnboardingViewModel(graph, router) })
