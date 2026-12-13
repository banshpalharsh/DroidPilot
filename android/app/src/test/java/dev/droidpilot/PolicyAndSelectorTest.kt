package dev.droidpilot

import dev.droidpilot.a11y.NodeData
import dev.droidpilot.a11y.Selector
import dev.droidpilot.agent.Category
import dev.droidpilot.agent.Decision
import dev.droidpilot.agent.PolicyRules
import dev.droidpilot.agent.ToolCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyAndSelectorTest {
    private fun node(id: Int, text: String? = null, desc: String? = null, rid: String? = null, cls: String = "android.widget.Button", clickable: Boolean = true) =
        NodeData(id, 0, 1, cls, text, desc, rid, "com.example", 0, 0, 100, 50, clickable = clickable)

    @Test fun destructiveCanNeverBeAutoAllowed() {
        assertEquals(Decision.ASK, PolicyRules.decide(Category.DESTRUCTIVE, Decision.ALLOW))
        assertEquals(Decision.DENY, PolicyRules.decide(Category.DESTRUCTIVE, Decision.DENY))
        assertEquals(Decision.ALLOW, PolicyRules.decide(Category.NORMAL, Decision.ALLOW))
    }

    @Test fun escalationNeverDowngrades() {
        assertEquals(Category.SENSITIVE, PolicyRules.max(Category.SENSITIVE, Category.READ))
        assertEquals(Category.DESTRUCTIVE, PolicyRules.max(Category.NORMAL, Category.DESTRUCTIVE))
    }

    @Test fun sensitiveLabels() {
        assertTrue(PolicyRules.isSensitiveLabel("Send"))
        assertTrue(PolicyRules.isSensitiveLabel(null, "Pay ₹500"))
        assertTrue(PolicyRules.isSensitiveLabel("Place order"))
        assertTrue(PolicyRules.isSensitiveLabel("Uninstall"))
        assertFalse(PolicyRules.isSensitiveLabel("Settings"))
        assertFalse(PolicyRules.isSensitiveLabel("Sender name")) // word boundary
        assertFalse(PolicyRules.isSensitiveLabel(null, ""))
    }

    @Test fun sensitivePackages() {
        assertTrue(PolicyRules.isSensitivePackage("com.phonepe.app"))
        assertTrue(PolicyRules.isSensitivePackage("com.android.settings"))
        assertTrue(PolicyRules.isSensitivePackage("com.example.mybank"))
        assertFalse(PolicyRules.isSensitivePackage("com.android.chrome"))
    }

    @Test fun selectorMatching() {
        val n = node(3, text = "Search", rid = "com.android.chrome:id/search_box")
        assertTrue(Selector(textContains = "sea").matches(n))
        assertTrue(Selector(text = "Search").matches(n))
        assertFalse(Selector(text = "search").matches(n)) // exact text is case-sensitive
        assertTrue(Selector(resourceId = "search_box").matches(n))
        assertTrue(Selector(resourceId = "com.android.chrome:id/search_box").matches(n))
        assertFalse(Selector(resourceId = "box").matches(n))
        assertTrue(Selector(className = "button").matches(n))
        assertTrue(Selector(elementId = 3).matches(n))
        assertFalse(Selector(elementId = 4).matches(n))
        assertFalse(Selector(textContains = "Search", clickable = false).matches(n))
        assertTrue(Selector(contentDesc = "close").matches(node(5, desc = "Close dialog")))
        assertTrue(Selector().isEmpty)
    }

    @Test fun windowsNeverMatch() {
        val w = node(0, text = "app com.example").copy(isWindow = true)
        assertFalse(Selector(textContains = "app").matches(w))
    }

    @Test fun passwordTextIsMaskedInOutput() {
        val p = node(9, text = "hunter2", cls = "android.widget.EditText").copy(password = true, editable = true)
        assertFalse(p.line().contains("hunter2"))
        assertEquals("••••", p.toMap()["text"])
    }

    @Test fun catalogHasAllCategories() {
        assertEquals(Category.DESTRUCTIVE, ToolCatalog.categories["delete_file"])
        assertEquals(Category.READ, ToolCatalog.categories["capture_screen"])
        assertTrue(ToolCatalog.sequenceSteps.all { it == "sleep" || ToolCatalog.categories.containsKey(it) })
        assertFalse("execute_ui_sequence" in ToolCatalog.sequenceSteps) // no nesting
    }
}
