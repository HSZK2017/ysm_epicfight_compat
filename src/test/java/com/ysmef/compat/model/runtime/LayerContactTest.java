package com.ysmef.compat.model.runtime;

import com.ysmef.compat.model.runtime.LayerContact.Face;
import com.ysmef.compat.model.runtime.LayerContact.Point;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LayerContactTest {
    private static Point point(float x, float y, float z) {
        var p = new Point();
        p.x = x;
        p.y = y;
        p.z = z;
        return p;
    }

    private static float required(Face inner, Face outer) {
        inner.update();
        outer.update();
        var limits = new LayerContact.Limits();
        limits.reset(.002f);
        LayerContact.constrain(inner, outer, limits);
        return limits.free;
    }

    @Test
    void crossedEdgesWithoutAnyContainedCornerStillRequireSeparation() {
        var a = new Face(point(-2, 0, .1f), point(2, 0, .1f), point(-2, .2f, .1f));
        var b = new Face(point(0, -2, 0), point(0, 2, 0), point(.2f, -2, 0));
        assertEquals(.102f, required(a, b), 1e-6f);
        assertEquals(0, required(b, a));
    }

    @Test
    void contactAtTheHemDoesNotDirectlyDisplaceTheBelt() {
        var inner = new Face(point(-2, 0, 0), point(2, 0, 0), point(0, 3, 0));
        var outer = new Face(point(-.5f, 1, .1f), point(.5f, 1, .1f), point(0, .2f, -.1f));
        outer.a.waist = outer.b.waist = 1;
        inner.update();
        outer.update();
        var limits = new LayerContact.Limits();
        limits.reset(.002f);
        LayerContact.constrain(inner, outer, limits);
        assertEquals(.102f, limits.free, 1e-6f);
        assertEquals(0, limits.waist, 1e-6f);
    }

    @Test
    void containmentOnEitherSideAndDisjointTrianglesWithOverlappingBounds() {
        var a = new Face(point(0, 0, 0), point(3, 0, 0), point(0, 3, 0));
        var b = new Face(point(1, 1, .1f), point(1, 1.1f, -.2f), point(1.1f, 1, 0));
        var c = new Face(point(2, 2, -1), point(2, 4, -1), point(4, 2, -1));
        assertEquals(.202f, required(a, b), 1e-6f);
        assertEquals(.102f, required(b, a), 1e-6f);
        assertEquals(0, required(a, c));
        assertEquals(.002f, required(a, a), 1e-6f);
    }
}
