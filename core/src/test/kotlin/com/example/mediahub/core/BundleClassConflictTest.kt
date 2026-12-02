package com.example.mediahub.core

import com.example.mediahub.core.dynamic.BundleClassConflicts
import com.example.mediahub.core.dynamic.BundleJarClasses
import com.example.mediahub.core.dynamic.BundleClassConflictKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BundleClassConflictTest {

    private fun jar(name: String, vararg classes: String) = BundleJarClasses(name, classes.toList())

    @Test
    fun noDuplicatesMeansNoConflict() {
        val a = BundleClassConflicts.analyze(
            listOf(
                jar("a.jar", "com.github.catvod.spider.Demo", "com.example.Base"),
                jar("b.jar", "com.github.catvod.spider.Other", "com.example.OtherBase"),
            ),
            cspKey = "Demo",
        )
        assertTrue(a.conflicts.isEmpty())
        assertFalse(a.hasFatal)
        assertFalse(BundleClassConflicts.needsSharedLoader(a))
    }

    @Test
    fun shimLeakIsFatalEvenInASingleJar() {
        val a = BundleClassConflicts.analyze(
            listOf(
                jar("a.jar", "com.github.catvod.spider.Demo", "com.google.gson.Gson"),
                jar("b.jar", "com.github.catvod.spider.Other"),
            ),
            cspKey = "Demo",
        )
        assertTrue(a.hasFatal)
        val leak = a.conflicts.first { it.kind == BundleClassConflictKind.SHIM_LEAK }
        assertEquals("com.google.gson.Gson", leak.className)
        assertTrue(leak.jars == listOf("a.jar"))
        assertTrue(a.fatalMessage().contains("宿主垫片被夹带"))
    }

    @Test
    fun duplicateEntryIsFatalAndNamesBothJars() {
        val a = BundleClassConflicts.analyze(
            listOf(
                jar("siteA.jar", "com.github.catvod.spider.Demo", "com.example.Base"),
                jar("siteB.jar", "com.github.catvod.spider.Demo", "com.example.OtherBase"),
            ),
            cspKey = "Demo",
        )
        assertTrue(a.hasFatal)
        val dup = a.conflicts.first { it.kind == BundleClassConflictKind.DUPLICATE_ENTRY }
        assertEquals("com.github.catvod.spider.Demo", dup.className)
        assertEquals(listOf("siteA.jar", "siteB.jar"), dup.jars)
        assertTrue(a.fatalMessage().contains("入口类重复"))
    }

    @Test
    fun duplicateEntryDetectsSpiderSuffixAndPrefixForms() {
        val withSuffix = BundleClassConflicts.analyze(
            listOf(jar("a.jar", "com.x.DemoSpider"), jar("b.jar", "com.x.DemoSpider")),
            cspKey = "Demo",
        )
        assertTrue(withSuffix.hasFatal)
        assertTrue(withSuffix.conflicts.any { it.kind == BundleClassConflictKind.DUPLICATE_ENTRY })

        val withPrefix = BundleClassConflicts.analyze(
            listOf(jar("a.jar", "com.x.DemoCustomSpider"), jar("b.jar", "com.x.DemoCustomSpider")),
            cspKey = "Demo",
        )
        assertTrue(withPrefix.conflicts.any { it.kind == BundleClassConflictKind.DUPLICATE_ENTRY })
    }

    @Test
    fun duplicateSharedClassIsNonFatalButRequiresSharedLoader() {
        val a = BundleClassConflicts.analyze(
            listOf(
                jar("main.jar", "com.github.catvod.spider.Demo", "com.example.BaseSpider"),
                jar("extra.jar", "com.example.BaseSpider", "com.example.Util"),
            ),
            cspKey = "Demo",
        )
        assertFalse(a.hasFatal)
        assertTrue(a.conflicts.any { it.kind == BundleClassConflictKind.DUPLICATE_SHARED })
        assertTrue(BundleClassConflicts.needsSharedLoader(a))
        assertTrue(a.sharedSummary().contains("com.example.BaseSpider"))
        assertTrue(a.sharedSummary().contains("main.jar,extra.jar"))
    }

    @Test
    fun duplicateNonEntryClassDoesNotBecomeEntry() {
        val a = BundleClassConflicts.analyze(
            listOf(jar("a.jar", "com.x.Helper"), jar("b.jar", "com.x.Helper")),
            cspKey = "Demo",
        )
        assertFalse(a.hasFatal)
        assertTrue(a.conflicts.all { it.kind == BundleClassConflictKind.DUPLICATE_SHARED })
    }

    @Test
    fun classNamesAreNormalizedFromSlashForm() {
        val a = BundleClassConflicts.analyze(
            listOf(jar("a.jar", "com/github/catvod/spider/Demo"), jar("b.jar", "com.github.catvod.spider.Demo")),
            cspKey = "Demo",
        )
        assertTrue(a.hasFatal)
        assertEquals(listOf("a.jar", "b.jar"), a.conflicts.first().jars)
    }

    @Test
    fun repeatedNameInOneJarCountsOnce() {
        val a = BundleClassConflicts.analyze(
            listOf(
                jar("a.jar", "com.x.Helper", "com.x.Helper", "com.github.catvod.spider.Demo"),
                jar("b.jar", "com.y.Other"),
            ),
            cspKey = "Demo",
        )
        assertTrue(a.conflicts.isEmpty())
    }

    @Test
    fun emptyBundleIsSafe() {
        val a = BundleClassConflicts.analyze(emptyList(), "Demo")
        assertTrue(a.conflicts.isEmpty())
        assertFalse(a.hasFatal)
    }
}
