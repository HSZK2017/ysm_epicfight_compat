package com.ysmef.compat.ysm;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Locks the read-path traversal defense of {@link YsmModelPackage}: model ids
 * arrive from server sync / player NBT and must never escape
 * config/yes_steve_model. The write-path counterpart is covered by
 * {@code SanitizeTraversalTest}.
 */
class YsmModelPackageTraversalTest {

    @Test
    void legitimateRelativeIdsAreAccepted() {
        assertEquals(Paths.get("group", "model"), YsmModelPackage.relativeModelPath("group/model"));
        assertEquals(Paths.get("wine_fox", "01_taisho_maid"),
                YsmModelPackage.relativeModelPath("wine_fox/01_taisho_maid"));
        assertEquals(Paths.get("group", "model.ysm"), YsmModelPackage.relativeModelPath("group/model.ysm"));
        assertEquals(Paths.get("group/model"), YsmModelPackage.relativeModelPath("group\\model"));
    }

    @Test
    void traversalAndAbsoluteIdsAreRejected() {
        assertNull(YsmModelPackage.relativeModelPath(null));
        assertNull(YsmModelPackage.relativeModelPath(""));
        assertNull(YsmModelPackage.relativeModelPath("../evil"));
        assertNull(YsmModelPackage.relativeModelPath("a/../b"));
        assertNull(YsmModelPackage.relativeModelPath("a/../../b"));
        assertNull(YsmModelPackage.relativeModelPath(".."));
        assertNull(YsmModelPackage.relativeModelPath("..\\..\\evil"));
        assertNull(YsmModelPackage.relativeModelPath("/etc/passwd"));
        assertNull(YsmModelPackage.relativeModelPath("//server/share"));
        assertNull(YsmModelPackage.relativeModelPath("C:/Windows/win.ini"));
        assertNull(YsmModelPackage.relativeModelPath("a\0b"));
    }

    /**
     * The id is a name, and it is validated on the platform that received it - but a
     * Linux server can hold a model the Windows client that syncs it cannot represent.
     * {@code Paths.get} throws {@link java.nio.file.InvalidPathException} for those on
     * Windows, and that call sits on the render thread (see {@code YSMMeshLibrary
     * #findMesh}), so they must be rejected as names on every platform. Regression for
     * the audit finding "network-supplied model id reaches Paths.get unvalidated".
     */
    @Test
    void idsWindowsCannotUseAsAPathAreRejectedOnEveryPlatform() {
        assertNull(YsmModelPackage.relativeModelPath("a?b"));
        assertNull(YsmModelPackage.relativeModelPath("a*b"));
        assertNull(YsmModelPackage.relativeModelPath("a<b"));
        assertNull(YsmModelPackage.relativeModelPath("a>b"));
        assertNull(YsmModelPackage.relativeModelPath("a\"b"));
        assertNull(YsmModelPackage.relativeModelPath("a|b"));
        assertNull(YsmModelPackage.relativeModelPath("group/a?b"));
        assertNull(YsmModelPackage.relativeModelPath("a\u0001b"));
        assertNull(YsmModelPackage.relativeModelPath("group/model."));
        assertNull(YsmModelPackage.relativeModelPath("group/model "));
        assertNull(YsmModelPackage.relativeModelPath("CON"));
        assertNull(YsmModelPackage.relativeModelPath("nul.ysm"));
        assertNull(YsmModelPackage.relativeModelPath("group/COM1"));
        assertNull(YsmModelPackage.relativeModelPath("LPT9.txt"));
    }

    /**
     * The Windows rules must not turn into a blanket name filter: the ids real models
     * use (spaces inside a segment, non-ASCII names, dots before the extension, names
     * that merely start with a reserved word) have to keep working on every platform.
     */
    @Test
    void ordinaryModelNamesAreNotOverRejected() {
        assertEquals(Paths.get("group", "my model"), YsmModelPackage.relativeModelPath("group/my model"));
        assertEquals(Paths.get("自定义", "模型"), YsmModelPackage.relativeModelPath("自定义/模型"));
        assertEquals(Paths.get("group", "model.v2"),
                YsmModelPackage.relativeModelPath("group/model.v2"));
        assertEquals(Paths.get("console"), YsmModelPackage.relativeModelPath("console"));
        assertEquals(Paths.get("COM10"), YsmModelPackage.relativeModelPath("COM10"));
        assertEquals(Paths.get("group", "my-model_01"), YsmModelPackage.relativeModelPath("group/my-model_01"));
    }

    @Test
    void dotSegmentsAreNormalizedInsideTheRoot() {
        assertEquals(Paths.get("a", "b"), YsmModelPackage.relativeModelPath("a/./b"));
        assertEquals(Paths.get("a", "b"), YsmModelPackage.relativeModelPath("a//b"));
    }

    @Test
    void normalizedPathsStayRelative() {
        Path safe = YsmModelPackage.relativeModelPath("group/model");
        Path root = Paths.get("config", "yes_steve_model", "builtin");
        Path joined = root.resolve(safe).normalize();
        assertEquals(joined, root.resolve("group/model").normalize());
    }
}
