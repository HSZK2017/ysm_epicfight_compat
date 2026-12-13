package com.ysmef.compat.model.runtime;

import org.joml.Vector3f;

/**
 * One-sided triangle contact in the tangent plane of a layer. In projected overlap
 * the depth difference is linear, so its maximum is attained at an original vertex
 * or where two edges cross. Both are needed for long, narrow intersecting panels.
 */
final class LayerContact {
    static final class Point {
        final Vector3f position = new Vector3f();
        float x, y, z, lift, waist, beltLift;

        void project(Vector3f right, Vector3f up, Vector3f outward) {
            x = position.dot(right);
            y = position.dot(up);
            z = position.dot(outward);
            lift = beltLift = 0;
        }
    }

    static final class Face {
        final Point a, b, c;
        float minX, maxX, minY, maxY, minZ, maxZ, determinant;

        Face(Point a, Point b, Point c) {
            this.a = a;
            this.b = b;
            this.c = c;
        }

        void update() {
            minX = Math.min(a.x, Math.min(b.x, c.x));
            maxX = Math.max(a.x, Math.max(b.x, c.x));
            minY = Math.min(a.y, Math.min(b.y, c.y));
            maxY = Math.max(a.y, Math.max(b.y, c.y));
            minZ = Math.min(a.z, Math.min(b.z, c.z));
            maxZ = Math.max(a.z, Math.max(b.z, c.z));
            determinant = cross(b.x - a.x, b.y - a.y, c.x - a.x, c.y - a.y);
        }

        private void vertex(Point p, boolean outerVertex, Limits limits) {
            if (p.x < minX || p.x > maxX || p.y < minY || p.y > maxY || determinant == 0) return;
            float x = p.x - a.x, y = p.y - a.y;
            float u = cross(x, y, c.x - a.x, c.y - a.y) / determinant;
            float v = cross(b.x - a.x, b.y - a.y, x, y) / determinant;
            if (u < -1e-6f || v < -1e-6f || u + v > 1.000001f) return;
            float delta = (a.z - p.z) + u * (b.z - a.z) + v * (c.z - a.z);
            if (outerVertex) limits.add(delta, p.waist);
            else limits.add(-delta, a.waist + u * (b.waist - a.waist) + v * (c.waist - a.waist));
        }

        private void edge(Point p, Point q, Limits limits) {
            if ((p.x < minX && q.x < minX) || (p.x > maxX && q.x > maxX)
                    || (p.y < minY && q.y < minY) || (p.y > maxY && q.y > maxY)) return;
            crossing(p, q, a, b, limits);
            crossing(p, q, b, c, limits);
            crossing(p, q, c, a, limits);
        }
    }

    static final class Limits {
        float waist, free, gap;

        void reset(float gap) {
            waist = free = 0;
            this.gap = gap;
        }

        // Minimum squared correction satisfying w * waist + (1 - w) * free >= depth.
        // Maxima are monotone: later contacts cannot undo an earlier separation.
        void add(float depth, float weight) {
            float required = depth + gap;
            if (required <= 0) return;
            float w = Math.max(0, Math.min(1, weight)), t = 1 - w;
            float correction = required / (w * w + t * t);
            waist = Math.max(waist, w * correction);
            free = Math.max(free, t * correction);
        }

        void apply(Point p) {
            p.beltLift = Math.max(p.beltLift, waist);
            p.lift = Math.max(p.lift, free);
        }
    }

    static void constrain(Face inner, Face outer, Limits limits) {
        if (inner.maxZ + limits.gap <= outer.minZ || inner.maxX < outer.minX || inner.minX > outer.maxX
                || inner.maxY < outer.minY || inner.minY > outer.maxY) return;
        inner.vertex(outer.a, true, limits);
        inner.vertex(outer.b, true, limits);
        inner.vertex(outer.c, true, limits);
        outer.vertex(inner.a, false, limits);
        outer.vertex(inner.b, false, limits);
        outer.vertex(inner.c, false, limits);
        outer.edge(inner.a, inner.b, limits);
        outer.edge(inner.b, inner.c, limits);
        outer.edge(inner.c, inner.a, limits);
    }

    private static float cross(float ax, float ay, float bx, float by) {
        return ax * by - ay * bx;
    }

    private static void crossing(Point a, Point b, Point p, Point q, Limits limits) {
        float dx = b.x - a.x, dy = b.y - a.y, ex = q.x - p.x, ey = q.y - p.y;
        float divisor = cross(dx, dy, ex, ey);
        if (divisor == 0) return;
        float u = cross(p.x - a.x, p.y - a.y, ex, ey) / divisor;
        float v = cross(p.x - a.x, p.y - a.y, dx, dy) / divisor;
        if (u < 0 || u > 1 || v < 0 || v > 1) return;
        limits.add((a.z - p.z) + u * (b.z - a.z) - v * (q.z - p.z), p.waist + v * (q.waist - p.waist));
    }

    private LayerContact() {}
}
