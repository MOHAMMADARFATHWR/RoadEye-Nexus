package com.example

import android.content.Intent
import androidx.car.app.connection.CarConnection
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.PaneTemplate
import androidx.car.app.testing.TestCarContext
import androidx.test.core.app.ApplicationProvider
import com.example.auto.AndroidAutoConnectionMapper
import com.example.auto.RoadEyeCarAppService
import com.example.auto.RoadEyeCarSession
import com.example.auto.RoadEyeDashboardCarScreen
import com.example.auto.RoadEyeDiagnosticsCarScreen
import com.example.auto.RoadEyeHazardsCarScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidAutoRobolectricTest {

    @Test
    fun connectionMapper_mapsProjectionNativeAndStandbyStates() {
        val standby = AndroidAutoConnectionMapper.map(CarConnection.CONNECTION_TYPE_NOT_CONNECTED)
        assertFalse(standby.isConnected)
        assertEquals("STANDBY", standby.badgeLabel)

        val projection = AndroidAutoConnectionMapper.map(CarConnection.CONNECTION_TYPE_PROJECTION)
        assertTrue(projection.isConnected)
        assertEquals("CONNECTED", projection.badgeLabel)

        val native = AndroidAutoConnectionMapper.map(CarConnection.CONNECTION_TYPE_NATIVE)
        assertTrue(native.isConnected)
        assertEquals("AUTOMOTIVE OS", native.badgeLabel)
    }

    @Test
    fun carAppService_createsSessionAndValidator() {
        val controller = Robolectric.buildService(RoadEyeCarAppService::class.java)
        val service = controller.create().get()
        val session = service.onCreateSession(androidx.car.app.SessionInfo.DEFAULT_SESSION_INFO)
        assertTrue(session is RoadEyeCarSession)
        val validator = service.createHostValidator()
        assertTrue(validator != null)
        controller.destroy()
    }

    @Test
    fun dashboardScreen_returnsSixItemGridTemplate() {
        val testCarContext = TestCarContext.createCarContext(ApplicationProvider.getApplicationContext())
        val screen = RoadEyeDashboardCarScreen(testCarContext)
        val template = screen.onGetTemplate()
        assertTrue("Expected GridTemplate, got ${template::class.java.simpleName}", template is GridTemplate)
        val grid = template as GridTemplate
        assertEquals(6, grid.singleList?.items?.size)
        assertEquals("RoadEye Nexus", grid.title?.toString())
    }

    @Test
    fun hazardsScreen_returnsListTemplateWithReportActionsAndState() {
        val testCarContext = TestCarContext.createCarContext(ApplicationProvider.getApplicationContext())
        val screen = RoadEyeHazardsCarScreen(testCarContext)
        val template = screen.onGetTemplate()
        assertTrue("Expected ListTemplate, got ${template::class.java.simpleName}", template is ListTemplate)
        val list = template as ListTemplate
        val items = list.singleList?.items.orEmpty()
        assertTrue("Expected at least 3 rows (2 report actions + empty/hazard row)", items.size >= 3)
        assertEquals("Hazard Radar", list.title?.toString())
    }

    @Test
    fun diagnosticsScreen_returnsPaneTemplateWithFourRowsAndTwoActions() {
        val testCarContext = TestCarContext.createCarContext(ApplicationProvider.getApplicationContext())
        val screen = RoadEyeDiagnosticsCarScreen(testCarContext)
        val template = screen.onGetTemplate()
        assertTrue("Expected PaneTemplate, got ${template::class.java.simpleName}", template is PaneTemplate)
        val paneTemplate = template as PaneTemplate
        assertEquals(4, paneTemplate.pane.rows.size)
        assertEquals(2, paneTemplate.pane.actions.size)
        assertEquals("Vehicle Health", paneTemplate.title?.toString())
    }

    @Test
    fun carSession_onCreateScreenReturnsDashboardScreen() {
        val session = RoadEyeCarSession()
        val testCarContext = TestCarContext.createCarContext(ApplicationProvider.getApplicationContext())
        val controller = androidx.car.app.testing.SessionController(session, testCarContext, Intent())
        controller.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        val topScreen = testCarContext.getCarService(androidx.car.app.ScreenManager::class.java).top
        assertTrue("Expected RoadEyeDashboardCarScreen on top", topScreen is RoadEyeDashboardCarScreen)
        controller.moveToState(androidx.lifecycle.Lifecycle.State.DESTROYED)
    }
}
