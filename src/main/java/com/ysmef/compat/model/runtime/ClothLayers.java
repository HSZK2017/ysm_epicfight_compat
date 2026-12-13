package com.ysmef.compat.model.runtime;

import com.ysmef.compat.model.ClothSurface;
import com.ysmef.compat.model.SkinProfile;
import com.ysmef.compat.model.YSMMesh;
import com.ysmef.compat.model.runtime.LayerContact.Face;
import com.ysmef.compat.model.runtime.LayerContact.Point;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;

/** Project the light outer fabrics against the solved skirt and each preceding layer. */
final class ClothLayers {
    record Piece(String name, int layer, int start, int end, int[] vertices, int[] cells) {}
    record Patch(int layer, int[] pieces, Vector3f outward, boolean reversed) {}
    record Layout(SkinProfile skin, float[] xyz, Piece[] pieces, Patch[] patches,
                  int[] samples, SkinProfile.Overlay[] bindings, Map<Integer, Integer> overlaySamples) {}

    private record Corner(Vector3f rest, SkinProfile.Overlay binding) {}

    /** Build adjacency and weld UV/normal splits once, on the preparation worker. */
    static Layout prepare(SkinProfile skin, YsmPhysicsGeometry mesh, Vector3f[] rest) {
        if (skin.overlays().isEmpty()) return null;
        Map<String, Integer> order = new HashMap<>();
        for (String name : skin.panels()) order.put(name, 0);
        for (int i = 0; i < skin.layers().size(); i++) {
            for (String name : skin.layers().get(i)) order.put(name, i + 1);
        }
        List<Integer> samples = new ArrayList<>();
        Map<Integer, Integer> overlay = new HashMap<>();
        List<Piece> pieces = new ArrayList<>();
        int width = skin.columns();
        for (var part : mesh.parts()) {
            String name = part.name().substring(YSMMesh.BONE_PART_PREFIX.length());
            Integer layer = order.remove(name);
            if (layer == null) continue;
            int start = samples.size();
            int[] indices = part.vertexIndices().clone();
            if (indices.length == 0 || indices.length % 3 != 0) {
                throw new IllegalArgumentException("invalid triangles for " + name);
            }
            var cells = new TreeSet<Integer>();
            Map<Integer, Integer> local = new HashMap<>();
            Map<Corner, Integer> weld = new HashMap<>();
            for (int k = 0; k < indices.length; k++) {
                int index = indices[k];
                if (index < 0 || index >= mesh.positions().length / 3) {
                    throw new IllegalArgumentException("invalid layer vertex " + index);
                }
                Integer slot = local.get(index);
                if (slot == null) {
                    if (layer == 0) {
                        slot = samples.size();
                    } else {
                        var bind = skin.overlays().get(index);
                        if (bind == null || !bind.part().equals(name)) throw new IllegalArgumentException("invalid layer " + name);
                        cells.add(bind.cell());
                        int v = 3 * index;
                        float[] xyz = mesh.positions();
                        Corner key = new Corner(new Vector3f(xyz[v], xyz[v + 1], xyz[v + 2]), bind);
                        slot = weld.computeIfAbsent(key, ignored -> samples.size());
                        overlay.put(index, slot);
                    }
                    if (slot == samples.size()) samples.add(index);
                    local.put(index, slot);
                }
                indices[k] = slot;
            }
            pieces.add(new Piece(part.name(), layer, start, samples.size(), indices, ints(cells)));
        }
        if (!order.isEmpty() || overlay.size() != skin.overlays().size()) {
            throw new IllegalArgumentException("missing cloth layer geometry");
        }

        // Nearby parts share a projection axis. Opposite sides of a wrap need separate axes.
        List<Patch> patches = new ArrayList<>();
        for (int layer = 1; layer <= skin.layers().size(); layer++) {
            var pending = new TreeMap<Integer, Vector3f>();
            for (int i = 0; i < pieces.size(); i++) {
                Piece piece = pieces.get(i);
                if (piece.layer != layer) continue;
                Vector3f radial = new Vector3f();
                for (int cell : piece.cells) {
                    int start = cell - cell % width;
                    radial.add(rest[cell]).add(rest[next(cell, width)]);
                    for (int k = 0; k < width; k++) radial.fma(-2f / width, rest[start + k]);
                }
                if (!Float.isFinite(radial.lengthSquared()) || radial.lengthSquared() < 1e-10f) {
                    throw new IllegalArgumentException("ambiguous outer direction for " + piece.name);
                }
                pending.put(i, radial.normalize());
            }
            while (!pending.isEmpty()) {
                var first = pending.pollFirstEntry();
                Vector3f seed = first.getValue();
                Vector3f direction = new Vector3f(seed);
                List<Integer> group = new ArrayList<>();
                group.add(first.getKey());
                for (var entry : pending.entrySet()) {
                    if (seed.dot(entry.getValue()) > 0.5f) {
                        direction.add(entry.getValue());
                        group.add(entry.getKey());
                    }
                }
                group.forEach(pending::remove);
                // Determine winding once in bind space. A folded skirt may rotate past 90 degrees.
                Vector3f area = new Vector3f(), across = new Vector3f(), down = new Vector3f();
                for (int piece : group) addArea(area, pieces.get(piece), rest, width, across, down);
                patches.add(new Patch(layer, ints(group), direction.normalize(), area.dot(direction) < 0));
            }
        }
        return new Layout(skin, mesh.positions(), pieces.toArray(Piece[]::new), patches.toArray(Patch[]::new),
                ints(samples), samples.stream().map(skin.overlays()::get).toArray(SkinProfile.Overlay[]::new),
                Map.copyOf(overlay));
    }

    private static int[] ints(java.util.Collection<Integer> indices) {
        return indices.stream().mapToInt(Integer::intValue).toArray();
    }

    private static int next(int cell, int width) {
        return cell % width == width - 1 ? cell - width + 1 : cell + 1;
    }

    private static void addArea(Vector3f sum, Piece piece, Vector3f[] grid, int width,
                                Vector3f across, Vector3f down) {
        for (int a : piece.cells) {
            int b = next(a, width);
            grid[b].sub(grid[a], across).add(grid[b + width]).sub(grid[a + width]);
            grid[a + width].sub(grid[a], down).add(grid[b + width]).sub(grid[b]);
            sum.add(across.cross(down));
        }
    }

    private final Layout layout;
    private final Point[] points;
    private final LayerContact.Limits limits = new LayerContact.Limits();
    private final float[] pressure;
    private final Face[][] faces;
    private final Bounds[] bounds;

    private static final class Bounds {
        float minX, maxX, minY, maxY, maxZ;

        void update(Face[] faces) {
            minX = minY = Float.POSITIVE_INFINITY;
            maxX = maxY = maxZ = Float.NEGATIVE_INFINITY;
            for (Face face : faces) {
                face.update();
                minX = Math.min(minX, face.minX);
                maxX = Math.max(maxX, face.maxX);
                minY = Math.min(minY, face.minY);
                maxY = Math.max(maxY, face.maxY);
                maxZ = Math.max(maxZ, face.maxZ);
            }
        }

        boolean overlaps(Face face, float gap) {
            return maxZ + gap > face.minZ && minX <= face.maxX && maxX >= face.minX
                    && minY <= face.maxY && maxY >= face.minY;
        }
    }

    private final boolean[] visible;
    private final Vector3f[] previousGrid;
    private final Matrix4f previousFrame = new Matrix4f();
    private boolean cached;
    private final Map<Integer, Vector3f> output = new HashMap<>();
    private final Vector3f normal = new Vector3f(), right = new Vector3f(), up = new Vector3f();
    private final Vector3f across = new Vector3f(), down = new Vector3f();

    ClothLayers(Layout layout) {
        this.layout = layout;
        pressure = new float[layout.skin.columns() * layout.skin.rows()];
        previousGrid = new Vector3f[pressure.length];
        Arrays.setAll(previousGrid, i -> new Vector3f());
        points = new Point[layout.samples.length];
        for (int i = 0; i < points.length; i++) {
            points[i] = new Point();
            var bind = layout.bindings[i];
            if (bind != null && bind.cell() < layout.skin.columns()) points[i].waist = 1 - bind.v();
        }
        faces = new Face[layout.pieces.length][];
        visible = new boolean[faces.length];
        bounds = new Bounds[faces.length];
        Arrays.setAll(bounds, i -> new Bounds());
        for (int i = 0; i < faces.length; i++) {
            int[] v = layout.pieces[i].vertices;
            faces[i] = new Face[v.length / 3];
            for (int k = 0; k < v.length; k += 3) {
                faces[i][k / 3] = new Face(points[v[k]], points[v[k + 1]], points[v[k + 2]]);
            }
        }
        layout.overlaySamples.forEach((index, slot) -> output.put(index, points[slot].position));
    }

    boolean solve(ClothSurface surface, Predicate<String> shown, Vector3f[] grid, Matrix4f frame, float scale) {
        // Reuse only identical poses of this entity. Visibility can change even on a paused frame.
        boolean same = cached && previousFrame.equals(frame);
        for (int i = 0; i < faces.length; i++) {
            boolean on = shown.test(layout.pieces[i].name);
            same &= visible[i] == on;
            visible[i] = on;
        }
        for (int i = 0; same && i < grid.length; i++) same = previousGrid[i].equals(grid[i]);
        if (!same) {
            cached = false;
            for (int i = 0; i < points.length; i++) {
                surface.position(layout.xyz, layout.samples[i], points[i].position);
            }
            for (Patch patch : layout.patches) {
                if (!orient(patch, grid, frame)) continue;
                project(patch, scale * layout.skin.layerGap());
                distribute(patch, grid);
            }
            for (Point point : points) if (!point.position.isFinite()) return false;
            for (int i = 0; i < grid.length; i++) previousGrid[i].set(grid[i]);
            previousFrame.set(frame);
            cached = true;
        }
        surface.setResolvedLayers(output);
        return true;
    }

    private void project(Patch patch, float gap) {
        for (Point p : points) p.project(right, up, normal);
        for (int i = 0; i < faces.length; i++) {
            if (visible[i] && layout.pieces[i].layer < patch.layer) {
                bounds[i].update(faces[i]);
            }
        }
        for (int piece : patch.pieces) {
            if (!visible[piece]) continue;
            for (Face outer : faces[piece]) {
                outer.update();
                limits.reset(gap);
                boolean belt = outer.a.waist > 0 || outer.b.waist > 0 || outer.c.waist > 0;
                for (int i = 0; i < faces.length; i++) {
                    if (!visible[i] || layout.pieces[i].layer >= patch.layer || !bounds[i].overlaps(outer, gap)) continue;
                    for (Face inner : faces[i]) {
                        if (!belt && inner.maxZ + gap <= outer.minZ + limits.free) continue;
                        LayerContact.constrain(inner, outer, limits);
                    }
                }
                // A lower bound on all corners protects the face interior as well.
                limits.apply(outer.a);
                limits.apply(outer.b);
                limits.apply(outer.c);
            }
        }
    }

    private void distribute(Patch patch, Vector3f[] grid) {
        // Share corrections across part boundaries. Raising all four supports keeps
        // every interpolated value >= its contact constraint, even after smoothing.
        Arrays.fill(pressure, 0);
        int width = layout.skin.columns();
        for (int index : patch.pieces) {
            if (!visible[index]) continue;
            Piece piece = layout.pieces[index];
            for (int k = piece.start; k < piece.end; k++) {
                float lift = points[k].lift;
                int a = layout.bindings[k].cell(), b = next(a, width);
                float top = a < width ? points[k].beltLift : lift;
                pressure[a] = Math.max(pressure[a], top);
                pressure[b] = Math.max(pressure[b], top);
                pressure[a + width] = Math.max(pressure[a + width], lift);
                pressure[b + width] = Math.max(pressure[b + width], lift);
            }
        }
        for (int pass = 0; pass < 3; pass++) {
            for (int a = 0; a < grid.length; a++) {
                spread(a, next(a, width), grid);
                if (a + width < grid.length) spread(a, a + width, grid);
            }
        }
        for (int index : patch.pieces) {
            if (!visible[index]) continue;
            Piece piece = layout.pieces[index];
            for (int k = piece.start; k < piece.end; k++) {
                var bind = layout.bindings[k];
                int a = bind.cell(), b = next(a, width);
                float u = bind.u(), v = bind.v();
                float top = (1 - u) * pressure[a] + u * pressure[b];
                float bottom = (1 - u) * pressure[a + width] + u * pressure[b + width];
                points[k].position.fma((1 - v) * top + v * bottom, normal);
            }
        }
    }

    private void spread(int a, int b, Vector3f[] grid) {
        // At the pinned belt attenuate only pressure propagated up from below.
        // Never cap the measured contact itself, even when a landing folds the hem back.
        boolean fromBelt = a < layout.skin.columns() && b >= layout.skin.columns();
        float diff = grid[a].distance(grid[b]) * 0.12f;
        float transfer = fromBelt ? 0.5f : 1;
        pressure[a] = Math.max(pressure[a], transfer * pressure[b] - diff);
        pressure[b] = Math.max(pressure[b], pressure[a] - diff);
    }

    private boolean orient(Patch patch, Vector3f[] grid, Matrix4f frame) {
        normal.zero();
        boolean any = false;
        for (int piece : patch.pieces) {
            if (!visible[piece]) continue;
            any = true;
            addArea(normal, layout.pieces[piece], grid, layout.skin.columns(), across, down);
        }
        if (!any) return false;
        if (normal.lengthSquared() < 1e-12f) frame.transformDirection(patch.outward, normal);
        else if (patch.reversed != (frame.determinant3x3() < 0)) normal.negate();
        normal.normalize();
        if (Math.abs(normal.y) < 0.9f) right.set(0, 1, 0);
        else right.set(1, 0, 0);
        right.cross(normal).normalize();
        normal.cross(right, up);
        return true;
    }
}
