package com.me2.android.projects

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ProjectBranchTest {
    @Test
    fun sanitizeBranchName_acceptsValidAndRejectsInvalid() {
        assertEquals("me2/tienda-kyoshi", ProjectStore.sanitizeBranchName("me2/tienda-kyoshi"))
        assertEquals("feature/v1.2_fix", ProjectStore.sanitizeBranchName("  feature/v1.2_fix "))
        assertEquals("", ProjectStore.sanitizeBranchName(""))
        assertEquals("", ProjectStore.sanitizeBranchName("../evil"))
        assertEquals("", ProjectStore.sanitizeBranchName("/leading"))
        assertEquals("", ProjectStore.sanitizeBranchName("trailing/"))
        assertEquals("", ProjectStore.sanitizeBranchName("a//b"))
        assertEquals("", ProjectStore.sanitizeBranchName("rama con espacios"))
    }

    @Test
    fun suggestBranchName_createsCleanSlug() {
        assertEquals("me2/kyoshi-refrigeracion", ProjectStore.suggestBranchName("KYOSHI Refrigeración!"))
        assertEquals("me2/proyecto", ProjectStore.suggestBranchName("   "))
    }

    @Test
    fun projectJson_roundTripsRamaAndIsBackwardCompatible() {
        val p = Me2Project(
            id = "p1",
            nombre = "Mi App",
            descripcion = "Desc",
            repo = "L0B091/demo",
            rama = "me2/mi-app",
            notas = "Notas"
        )
        val json = ProjectStore.toJson(p)
        assertEquals("me2/mi-app", json.optString("rama"))

        val restored = ProjectStore.fromJson(json)
        assertNotNull(restored)
        assertEquals("me2/mi-app", restored!!.rama)

        val backend = ProjectStore.backendJson(p, null)
        assertEquals("me2/mi-app", backend.optString("rama"))

        val legacy = JSONObject().put("id", "old1").put("nombre", "Viejo").put("repo", "L0B091/old")
        val parsedLegacy = ProjectStore.fromJson(legacy)
        assertNotNull(parsedLegacy)
        assertEquals("", parsedLegacy!!.rama)
    }

    @Test
    fun historyEntry_holdsRamaDefaultAndCustom() {
        val e1 = ProjectHistoryEntry(projectId = "p1", agente = "backend", servicio = "github", titulo = "Editó a.kt", repo = "L0B091/demo", rama = "me2/dev", path = "a.kt")
        assertEquals("me2/dev", e1.rama)
        val e2 = ProjectHistoryEntry(projectId = "p1", agente = "backend", servicio = "github", titulo = "Editó b.kt", repo = "L0B091/demo", path = "b.kt")
        assertEquals("", e2.rama)
    }
}
