package com.ysmef.compat.model.runtime;

import com.ysmef.compat.model.ClothSurface;
import com.ysmef.compat.model.JointTable;
import com.ysmef.compat.model.SkinProfile;
import com.ysmef.compat.model.YSMMesh;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import yesman.epicfight.api.utils.math.OpenMatrix4f;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

/**
 * A closed lattice shared by all panels of one garment. The existing per-entity
 * springs integrate drag, body motion and gravity. Their weighted positions are
 * goals for this projection, never independent final transforms on the panels.
 */
final class ConnectedCloth {
    record Sample(int segment, Vector3f bind, SkinProfile.Paint paint, float swing) {}
    record Link(int a, int b, float length, float stiffness) {}
    record Edge(int a, int b, Vector3f offset, float length) {}
    record Pattern(SkinProfile skin, Sample[] samples, Vector3f[] rest, int[] counts, Link[] links, Edge[] edges,
                   ClothLayers.Layout layers) {}

    static Pattern prepare(SkinProfile skin, YsmPhysicsGeometry mesh, YsmPhysicsParts.Segment[] segments,
                           boolean[] held) {
        var owners = new HashMap<Integer, Integer>();
        for (int i = 0; i < segments.length; i++) {
            for (int ordinal : segments[i].parts()) owners.put(ordinal, i);
        }
        int width = skin.columns();
        int size = width * skin.rows();
        var rest = vectors(size);
        int[] counts = new int[size];
        List<Sample> samples = new ArrayList<>();
        var seen = new HashSet<Integer>();
        for (var part : mesh.parts()) {
            String name = part.name().substring(YSMMesh.BONE_PART_PREFIX.length());
            if (!skin.panels().contains(name)) continue;
            Integer segment = owners.get(part.ordinal());
            if (segment == null || held[segment]) {
                throw new IllegalArgumentException("missing or held segment for " + name);
            }
            for (int index : part.vertexIndices()) {
                if (!seen.add(index)) continue;
                SkinProfile.Paint paint = skin.vertices().get(index);
                int i = index * 3;
                Vector3f v = new Vector3f(mesh.positions()[i], mesh.positions()[i + 1], mesh.positions()[i + 2]);
                int node = paint.node();
                counts[node]++;
                rest[node].add(v);
                // A corner already carried by the moving leg must not receive the full
                // torso pendulum a second time. At the belt the skin alone is the pin.
                float support = 0;
                for (int k = 0; k < paint.joints().length; k++) {
                    if (paint.joints()[k] == segments[segment].joint()) support += paint.weights()[k];
                }
                samples.add(new Sample(segment, v, paint, node < width ? 0 : skin.swing() * support));
            }
        }
        for (int i = 0; i < size; i++) {
            if (counts[i] == 0) throw new IllegalArgumentException("unbound cloth node " + i);
            rest[i].div(counts[i]);
        }
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            int next = neighbour(i, 1, width);
            if (i >= width) {
                add(links, rest, i, next, 0.92f); // hoop tension, including the last-to-first edge
                if (width > 4) add(links, rest, i, neighbour(i, 2, width), 0.12f);
            }
            if (i + width < size) {
                add(links, rest, i, i + width, 0.90f);
                add(links, rest, i, next + width, 0.26f);
                add(links, rest, next, i + width, 0.26f);
            }
            if (i + 2 * width < size) add(links, rest, i, i + 2 * width, 0.09f);
        }
        // The node centres need not coincide with the authored corners. Enforce the
        // actual panel edge lengths too, especially where adjacent panels overlap.
        List<Edge> edges = new ArrayList<>();
        for (var part : mesh.parts()) {
            if (!skin.panels().contains(part.name().substring(YSMMesh.BONE_PART_PREFIX.length()))) continue;
            int[] indices = part.vertexIndices();
            for (int k = 0; k < indices.length; k += 3) {
                for (int j = 0; j < 2; j++) {
                    int from = indices[k + j], to = indices[k + j + 1];
                    int a = skin.vertices().get(from).node(), b = skin.vertices().get(to).node();
                    if (a == b) continue;
                    float[] xyz = mesh.positions();
                    Vector3f edge = new Vector3f(xyz[to * 3] - xyz[from * 3],
                            xyz[to * 3 + 1] - xyz[from * 3 + 1], xyz[to * 3 + 2] - xyz[from * 3 + 2]);
                    float length = edge.length();
                    edges.add(new Edge(a, b, edge.sub(rest[b]).add(rest[a]), length));
                }
            }
        }
        return new Pattern(skin, samples.toArray(Sample[]::new), rest, counts,
                links.toArray(Link[]::new), edges.toArray(Edge[]::new), ClothLayers.prepare(skin, mesh, rest));
    }

    private static int neighbour(int i, int delta, int width) {
        return i - i % width + (i + delta) % width;
    }

    private static void add(List<Link> links, Vector3f[] rest, int a, int b, float stiffness) {
        float length = rest[a].distance(rest[b]);
        if (!(length > 1e-6f)) throw new IllegalArgumentException("collapsed cloth edge");
        links.add(new Link(a, b, length, stiffness));
    }

    private static Vector3f[] vectors(int count) {
        Vector3f[] array = new Vector3f[count];
        Arrays.setAll(array, i -> new Vector3f());
        return array;
    }

    private float[][] contact;
    private final Pattern pattern;
    private final ClothSurface surface;
    private final ClothLayers layers;
    private final Vector3f[] positions;
    private final OpenMatrix4f[] joints = new OpenMatrix4f[JointTable.NAMES.length];
    private final Matrix4f root = new Matrix4f();
    private final Vector3f point = new Vector3f(), scratch = new Vector3f(), velocity = new Vector3f();
    private final Vector3f centre = new Vector3f(), front = new Vector3f(), side = new Vector3f();

    ConnectedCloth(Pattern pattern) {
        this.pattern = pattern;
        this.positions = vectors(pattern.rest.length);
        this.surface = new ClothSurface(pattern.skin);
        this.layers = pattern.layers == null ? null : new ClothLayers(pattern.layers);
        Arrays.setAll(joints, i -> new OpenMatrix4f());
    }

    /** Re-skin the held spring pose even when LOD skips integration or another pass draws this entity. */
    ClothSurface project(YsmMeshSecondaryMotion.PoseSource poses, Matrix4f[] deltas, YsmBodyColliders body) {
        return project(poses, deltas, body, null, true);
    }

    ClothSurface project(YsmMeshSecondaryMotion.PoseSource poses, Matrix4f[] deltas, YsmBodyColliders body,
                         YSMMesh mesh, boolean layerCollision) {
        for (int i = 0; i < joints.length; i++) {
            OpenMatrix4f pose = poses.poseOf(i), origin = poses.toOriginOf(i);
            if (pose == null || origin == null) return null;
            OpenMatrix4f.mul(pose, origin, joints[i]);
        }
        YsmMeshSecondaryMotion.copyDeformation(joints[0], root);
        if (!root.isFinite() || Math.abs(root.determinant3x3()) < 1e-8f) return null;
        for (Vector3f v : positions) v.zero();
        for (Sample sample : pattern.samples) {
            SkinProfile.Paint paint = sample.paint;
            deltas[sample.segment].transformPosition(sample.bind, point);
            sample.bind.lerp(point, sample.swing, point);
            for (int k = 0; k < paint.joints().length; k++) {
                YsmMeshSecondaryMotion.transformPoint(joints[paint.joints()[k]], point, scratch);
                positions[paint.node()].fma(paint.weights()[k], scratch);
            }
        }
        for (int i = 0; i < positions.length; i++) positions[i].div(pattern.counts[i]);
        float scale = (float) Math.cbrt(Math.abs(root.determinant3x3()));
        if (body != null && contact == null) contact = clearances(body, pattern);
        constrain(pattern, positions, scale, body);
        for (Vector3f v : positions) if (!v.isFinite()) return null;
        surface.publish(root, pattern.rest, positions);
        if (layers != null && layerCollision && !layers.solve(surface,
                mesh == null ? name -> true : mesh::visibleClothPart, positions, root, scale)) return null;
        return surface;
    }

    private static float[][] clearances(YsmBodyColliders body, Pattern grid) {
        float[][] margins = new float[body.count()][grid.rest.length * 2];
        Vector3f mid = new Vector3f();
        for (int j = 0; j < body.count(); j++) {
            var v = body.bindVolume(j);
            float dx = v.axisX() * v.halfLength(), dy = v.axisY() * v.halfLength(), dz = v.axisZ() * v.halfLength();
            for (int k = 0; k < margins[j].length; k++) {
                int i = k / 2;
                Vector3f point = (k & 1) == 0 ? grid.rest[i]
                        : grid.rest[i].lerp(grid.rest[neighbour(i, 1, grid.skin.columns())], 0.5f, mid);
                float distance = YsmBodyColliders.distanceToSegment(point.x, point.y, point.z,
                        v.x() - dx, v.y() - dy, v.z() - dz, v.x() + dx, v.y() + dy, v.z() + dz);
                margins[j][k] = Math.min(v.radius() + 0.018f, distance);
            }
        }
        return margins;
    }

    // If a moving thigh passes through a long edge, nearest-point projection can push
    // the edge farther inside the skirt. Keep the midpoint on its original side of the
    // thigh. Bound the push so that a fast leg cannot stretch both neighbouring panels
    // by the full penetration depth in a single iteration.
    static float edgeContact(float lateral, float depth, float projected, float radius, float scale) {
        if (Math.abs(lateral) >= radius || Math.abs(depth) <= 0.5f * radius) return 0;
        float sign = Math.signum(depth);
        float clearance = scale * Math.min(Math.abs(depth), radius + 0.012f);
        float penetration = clearance - sign * projected;
        if (penetration <= 0) return 0;
        return sign * Math.min(0.33f * penetration, scale * radius * 0.20f);
    }

    private void constrain(Pattern grid, Vector3f[] p, float scale, YsmBodyColliders body) {
        int width = grid.skin.columns();
        final int passes = 8;
        for (int pass = 0; pass < passes; pass++) {
            for (int k = 0; k < grid.links.length; k++) {
                Link link = grid.links[(pass & 1) == 0 ? k : grid.links.length - 1 - k];
                Vector3f a = p[link.a], b = p[link.b];
                b.sub(a, scratch);
                float length = scratch.length();
                if (length < 1e-7f) continue;
                float error = (length - link.length * scale) / length;
                float correction = error * link.stiffness;
                if (link.a < width) {
                    b.fma(-correction, scratch);
                } else {
                    a.fma(0.5f * correction, scratch);
                    b.fma(-0.5f * correction, scratch);
                }
            }
            for (Edge edge : grid.edges) {
                if (edge.a < width && edge.b < width) continue;
                root.transformDirection(edge.offset, scratch).add(p[edge.b]).sub(p[edge.a]);
                float length = scratch.length();
                if (length < 1e-7f) continue;
                float error = (length - edge.length * scale) / length;
                float correction = 0.21f * Math.copySign(Math.max(0, Math.abs(error) - 0.08f), error);
                if (edge.a >= width) p[edge.a].fma(correction, scratch);
                if (edge.b >= width) p[edge.b].fma(-correction, scratch);
            }
            if (body == null) continue;
            for (int j = 0; j < body.count(); j++) {
                int joint = body.jointOf(j);
                if (joint < JointTable.THIGH_R || joint > JointTable.KNEE_L) continue;
                var volume = body.bindVolume(j);
                boolean thigh = joint == JointTable.THIGH_R || joint == JointTable.THIGH_L;
                if (thigh) {
                    centre.set(volume.x(), volume.y(), volume.z());
                    YsmMeshSecondaryMotion.transformPoint(joints[joint], centre, centre);
                    YsmMeshSecondaryMotion.transformDirection(joints[joint], side.set(1, 0, 0), side).normalize();
                    YsmMeshSecondaryMotion.transformDirection(joints[joint], front.set(0, 0, 1), front).normalize();
                }
                for (int i = width; i < p.length; i++) {
                    // A fast kick can move a thigh through the garment between samples.
                    // Retain the bind side in the moving thigh frame so nearest-point
                    // collision cannot trap the front of the skirt behind the leg.
                    if (thigh) {
                        Vector3f rest = grid.rest[i];
                        float dz = rest.z - volume.z();
                        float lateral = Math.abs(rest.x - volume.x());
                        float reach = volume.radius() * 1.4f;
                        if (Math.signum(rest.x - volume.x()) == Math.signum(volume.x()) && lateral > 0.25f * volume.radius()) {
                            float sign = Math.signum(volume.x());
                            float distance = sign * p[i].sub(centre, scratch).dot(side);
                            float clearance = scale * Math.min(lateral, volume.radius() + 0.012f);
                            if (distance < clearance) p[i].fma(0.55f * (clearance - distance) * sign, side);
                        }
                        if (lateral < reach && Math.abs(dz) > 0.5f * volume.radius()) {
                            float sign = Math.signum(dz);
                            float distance = sign * p[i].sub(centre, scratch).dot(front);
                            float clearance = scale * Math.min(Math.abs(dz), volume.radius() + 0.012f);
                            if (distance < clearance) {
                                p[i].fma(0.50f * (clearance - distance) * sign, front);
                            }
                        }
                    }
                    body.resolveCloth(p[i], velocity.zero(), j, contact[j][i * 2] * scale);
                    // Long hems can cross a thigh with both end points outside it.
                    int neighbour = neighbour(i, 1, width);
                    Vector3f next = p[neighbour];
                    p[i].lerp(next, 0.5f, point);
                    // Leave two passes for length constraints and ordinary capsule contact.
                    if (thigh && pass < passes - 2) {
                        Vector3f a = grid.rest[i], b = grid.rest[neighbour];
                        float push = edgeContact((a.x + b.x) * 0.5f - volume.x(),
                                (a.z + b.z) * 0.5f - volume.z(), point.sub(centre, scratch).dot(front),
                                volume.radius(), scale);
                        if (push != 0) {
                            p[i].fma(push, front);
                            next.fma(push, front);
                            p[i].lerp(next, 0.5f, point);
                        }
                    }
                    scratch.set(point);
                    if (body.resolveCloth(point, velocity.zero(), j, contact[j][i * 2 + 1] * scale)) {
                        point.sub(scratch);
                        p[i].add(point);
                        next.add(point);
                    }
                }
            }
        }
    }
}
